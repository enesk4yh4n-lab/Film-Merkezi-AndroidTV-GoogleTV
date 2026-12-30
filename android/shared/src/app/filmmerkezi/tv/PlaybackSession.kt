package app.filmmerkezi.tv

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Timeline
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.DecoderReuseEvaluation
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.util.TreeMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors

private const val MEDIA3_SEEK_LOAD_GRACE_MS = 45_000L

/** One Media3 engine at a time. Metadata/JS lifetimes do not own the playback state machine. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class PlaybackSession(
    private val context: Context,
    private val listener: Listener,
    startupTimeoutMs: Long = 20000,
    stallTimeoutMs: Long = 30000,
    private val resolutionTimeoutMs: Long = 45000
) : AutoCloseable {
    companion object {
        // TLS close_notify can perform socket I/O, including ConnectionPool.evictAll().
        // Retired transports are never closed by the UI/Media3 application looper.
        private val transportCleanup = Executors.newSingleThreadExecutor { task -> Thread(task, "FilmMediaCleanup").apply { isDaemon = true } }
        private val liveSessions=java.util.Collections.newSetFromMap(java.util.WeakHashMap<PlaybackSession,Boolean>())
        internal fun hasActivePlayback()=synchronized(liveSessions){liveSessions.any{it.active}}
        private val sidecarTrackId=Regex("^(?:[0-9]+:)*(fm-sidecar:[0-9]+:[0-9]+)$")
    }
    interface Listener {
        fun onEngineChanged(player: ExoPlayer?)
        fun onMessage(resource: Int, label: String = "")
        fun onEnded() {}
        fun onTracksAvailable() {}
        fun onSourcesExhausted(message:String) {}
        fun onFirstFrame() {}
        fun onActiveSource(source:JSONObject?) {}
        fun describeResolutionError(error: Throwable): String? = null
    }
    fun interface SourceLookup {
        /** Starts asynchronous metadata work. Closing must cancel it without blocking. */
        fun resolve(option:JSONObject, result:(JSONObject?,Throwable?)->Unit):AutoCloseable
    }
    var player: ExoPlayer? = null
        private set
    val active: Boolean get() = sources.isNotEmpty()
    var diagnosticsEnabled = false
    var automaticSources=true
    var crossSiteSources=true
    private var discoveryPending=false
    private var waitingForSources=false
    private var automaticSwitchPending = false
    private val handler = Handler(Looper.getMainLooper())
    private val guard = PlaybackGuard(startupTimeoutMs, stallTimeoutMs)
    private val mediaLoads = mutableMapOf<Long, android.net.Uri>()
    @Volatile private var sources = emptyList<JSONObject>()
    init{synchronized(liveSessions){liveSessions.add(this)}}
    private var originals=emptyList<JSONObject>()
    private var previousSource:String?=null
    private var currentSourceId:String?=null
    data class SubtitleFile(val id:String,val uri:android.net.Uri,val mime:String,val factory:androidx.media3.datasource.DataSource.Factory)
    private var subtitleFiles=emptyMap<String,SubtitleFile>()
    var navigation=PlaybackNavigation.empty
        private set
    private var previewFactory:androidx.media3.datasource.DataSource.Factory?=null
    data class PreviewFile(val preview:VideoPreview,val factory:androidx.media3.datasource.DataSource.Factory)
    fun previewAt(time:Long):PreviewFile? {
        val factory=previewFactory?:return null
        return navigation.previews.lastOrNull{time>=it.start&&time<it.end}?.let{PreviewFile(it,factory)}
    }
    fun selectedSubtitleFile():SubtitleFile? {
        val groups=player?.currentTracks?.groups?:return null
        for(group in groups)if(group.type==C.TRACK_TYPE_TEXT){
            for(i in 0 until group.length)if(group.isTrackSelected(i)){
                // Media3 prefixes format IDs with the child index when sources are merged.
                val id=sidecarTrackId.matchEntire(group.getTrackFormat(i).id.orEmpty())?.groupValues?.get(1)
                subtitleFiles[id]?.let{return it}
            }
        }
        return null
    }
    var loopStart:Long?=null
        private set
    var loopEnd:Long?=null
        private set
    private var speed=1f
    private val refreshed=mutableSetOf<Int>()
    private val refreshAt=mutableMapOf<Int,Long>()
    private var refreshes=0
    private var selector:DefaultTrackSelector?=null
    private val device by lazy{PlaybackDevicePolicy(context.applicationContext)}
    private data class TrackLanguage(val language:String,val role:Int)
    private val sessionLanguages=mutableMapOf<Int,TrackLanguage>()
    private var subtitleChoice:SubtitlePolicy?=null
    private val subtitlePolicy get()=subtitleChoice?:configuredSettings.subtitles
    private val textEnabled get()=subtitlePolicy!=SubtitlePolicy.OFF
    private val audioLanguage get()=sessionLanguages[C.TRACK_TYPE_AUDIO]?.language?:configuredSettings.audio
    private val textLanguage get()=sessionLanguages[C.TRACK_TYPE_TEXT]?.language?:configuredSettings.text
    private val preferSourceAudio get()=configuredSettings.sourceAudio&&sessionLanguages[C.TRACK_TYPE_AUDIO]==null
    private var qualityHeight=0
    private var configuredSettings=PlaybackSettings()
    private var sessionBuffer=BufferProfile.AUTO
    private val bufferTargetBytes get() = sessionBuffer.targetBytes(Runtime.getRuntime().maxMemory())
    var candidateAllowed:(JSONObject)->Boolean={true}
    private val manual=mutableMapOf<Int,Pair<TrackGroup,Int>>()
    private var endedNotified=false
    private var lastDiagnosticMs=0L
    internal data class TrackChoice(val revision:Long,val group:TrackGroup,val index:Int,val format:Format,val selected:Boolean,val variantId:String?=null)
    private val triedVariants=mutableSetOf<String>()
    private var sourceLookup:SourceLookup?=null
    private var pendingLookup:AutoCloseable?=null
    private var lookupDeadline:Runnable?=null
    private fun finishLookup(cancel:Boolean){
        lookupDeadline?.let(handler::removeCallbacks);lookupDeadline=null
        val pending=pendingLookup;pendingLookup=null;resolving=false
        if(cancel)runCatching{pending?.close()}
    }
    private var resolving=false
    private var client: OkHttpClient? = null
    private var fixtureBase: String? = null
    private var recovery = PlaybackRecovery(0)
    private var attempt = 0L
    private var recovering = false
    private var suspended = false
    private var terminal = false
    private var position = 0L
    private var knownDuration = 0L
    private var wantedToPlay = true
    private var attemptHadProgress = false
    private var attemptPrepared = false
    private var firstFrame = false
    private var attemptStartedMs = 0L
    private var firstFrameMs: Long? = null
    private var terminalError: String? = null
    private var lastFailure: String? = null
    private var lastFailureSummary: String? = null
    private var lastFailurePosition: Long? = null
    private var httpCode: Int? = null
    private var headerVariant: String? = null
    private var rebufferCount = 0
    private var rebufferStarted = 0L
    private var rebufferMs = 0L
    private var droppedFrames = 0
    private var audioUnderruns = 0
    private var transferBytes = 0L
    private var transferMs = 0L
    private var videoCodec: String? = null
    private var videoCapabilityProbe: String? = null
    private var videoDecoder: String? = null
    private var switches = 0
    private var restarts = 0
    private var enginesCreated = 0
    private var engineInstancesUsed = 0
    private val events = ArrayDeque<JSONObject>()
    private var lastTracks = JSONArray()
    private val ticker = object : Runnable {
        override fun run() {
            val p = player ?: return
            val a=loopStart;val b=loopEnd
            if(a!=null&&b!=null&&p.isPlaying&&p.currentPosition>=b&&p.isCurrentMediaItemSeekable)p.seekTo(a)
            if(diagnosticsEnabled&&SystemClock.elapsedRealtime()-lastDiagnosticMs>=15000){
                lastDiagnosticMs=SystemClock.elapsedRealtime();event("metrics")
            }
            if (!suspended && !terminal && !recovering && !resolving) {
                val failure = guard.observe(SystemClock.elapsedRealtime(),
                    p.playWhenReady && p.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE && p.playbackState != Player.STATE_ENDED,
                    firstFrame, p.currentPosition, p.videoDecoderCounters?.renderedOutputBufferCount ?: 0)
                if (failure != null) fail(failure, "watchdog:${failure.name}",
                    if (failure == PlaybackRecovery.Failure.STARTUP) R.string.player_no_picture else R.string.player_stalled)
            }
            handler.postDelayed(this, 500)
        }
    }
    private fun mainThread() { check(Looper.myLooper() == Looper.getMainLooper()) { "Playback must use the main application looper" } }
    private fun event(kind: String, detail: String = "") {
        if (!diagnosticsEnabled) return
        if (events.size == 64) events.removeFirst()
        events.addLast(objectOf("atMs" to SystemClock.elapsedRealtime(), "kind" to kind, "detail" to detail.take(240), "sourceIndex" to recovery.index))
        // Local opt-in diagnostics only. Never include media URLs, cookies or headers.
        android.util.Log.i("FilmPlayback",kind+" source="+recovery.index+" rebuffer="+rebufferCount+" ms="+rebufferMs+
            " meanBps="+if(transferMs>0)transferBytes*8000/transferMs else 0)
    }
    fun preferences(audio:String,text:String,textOn:Boolean,height:Int)=configure(configuredSettings.copy(audio=audio,text=text,subtitles=if(textOn)SubtitlePolicy.ON else SubtitlePolicy.OFF,preferredHeight=height.coerceAtLeast(0)))
    val automaticQuality get()=qualityHeight==0&&manual[C.TRACK_TYPE_VIDEO]==null
    val subtitlesEnabled get()=textEnabled
    fun configure(value:PlaybackSettings){
        mainThread()
        fun matches(type:Int,language:String,role:Int?):Boolean {
            val selected=manual[type]?:return false
            val f=player?.currentTracks?.groups?.firstOrNull{it.mediaTrackGroup==selected.first}?.let{trackFormat(it,selected.second)}?:return false
            return PlaybackPreferencePolicy.matches(f.language,language)&&(role==null||f.roleFlags==role)
        }
        if(C.TRACK_TYPE_AUDIO !in sessionLanguages&&(configuredSettings.audio!=value.audio||configuredSettings.sourceAudio!=value.sourceAudio||configuredSettings.audioRole!=value.audioRole)&&!matches(C.TRACK_TYPE_AUDIO,value.audio,value.audioRole))manual.remove(C.TRACK_TYPE_AUDIO)
        if(subtitleChoice==null&&(configuredSettings.text!=value.text||configuredSettings.subtitles!=value.subtitles||configuredSettings.textRole!=value.textRole)&&!matches(C.TRACK_TYPE_TEXT,value.text,value.textRole))manual.remove(C.TRACK_TYPE_TEXT)
        if(qualityHeight!=value.preferredHeight)manual.remove(C.TRACK_TYPE_VIDEO)
        configuredSettings=value;qualityHeight=value.preferredHeight
        player?.currentTracks?.let(::applySafeTracks)
    }
    fun setPlaying(value:Boolean){
        mainThread();wantedToPlay=value;player?.playWhenReady=value
    }
    private fun trackFormat(group:Tracks.Group,index:Int):Format {
        val format=group.getTrackFormat(index)
        if(group.type!=C.TRACK_TYPE_AUDIO&&group.type!=C.TRACK_TYPE_TEXT)return format
        val metadata=if(group.type==C.TRACK_TYPE_AUDIO){
            val audio=sources.getOrNull(recovery.index)?.optJSONArray("audioStreams")
            val at=player?.currentTracks?.groups.orEmpty().filter{it.type==C.TRACK_TYPE_AUDIO}.indexOfFirst{it.mediaTrackGroup==group.mediaTrackGroup}
            audio?.optJSONObject(at)
        }else null
        val name=metadata?.optString("label")?.takeIf{it.isNotBlank()}?:format.label
        val language=metadata?.optString("language")?.takeIf{it.isNotBlank()}?:format.language
        val mapped=PlaybackPreferencePolicy.trackLanguage(language,name)
        val selected=if(mapped=="tr"&&PlaybackPreferencePolicy.normalizedLanguage(language) in setOf("","und"))mapped else language
        return if(selected==format.language&&name==format.label)format else format.buildUpon().setLanguage(selected).setLabel(name).build()
    }
    fun trackChoices(type:Int):List<TrackChoice>{
        mainThread()
        if(type==C.TRACK_TYPE_VIDEO){
            val source=sources.getOrNull(recovery.index)
            val variants=source?.let(PlaybackVariants::all).orEmpty().filter{device.allows(PlaybackVariants.format(it),true)}.groupBy{it.optInt("height")}.values.map{group->
                group.firstOrNull{it.optString("id")==source?.optString("variantId")}
                    ?:group.firstOrNull{it.optJSONArray("audioStreams")?.length()==0}?:group.first()}
            if(variants.isNotEmpty()){
                val formats=variants.map(PlaybackVariants::format)
                val group=TrackGroup("variants-${source!!.optString("id")}",*formats.toTypedArray())
                return variants.mapIndexedNotNull{i,v->if(device.allows(formats[i],true))TrackChoice(attempt,group,i,formats[i],v.optString("id")==source.optString("variantId"),v.optString("id"))else null}
            }
        }
        return player?.currentTracks?.groups.orEmpty().filter{it.type==type}.flatMap{g->
            (0 until g.length).filter{device.allows(g.getTrackFormat(it),g.isTrackSupported(it))}.map{i->
                TrackChoice(attempt,g.mediaTrackGroup,i,trackFormat(g,i),g.isTrackSelected(i))}
        }
    }
    fun chooseTrack(type:Int,choice:TrackChoice?):Boolean {
        mainThread()
        if(choice!=null&&(choice.revision!=attempt||trackChoices(type).none{it.group==choice.group&&it.index==choice.index}))return false
        if(type==C.TRACK_TYPE_VIDEO&&sources.getOrNull(recovery.index)?.let{PlaybackVariants.all(it).isNotEmpty()}==true){
            val source=JSONObject(sources[recovery.index].toString())
            qualityHeight=choice?.format?.height?.coerceAtLeast(0)?:0
            if(choice==null)source.remove("variantId")else source.put("variantId",choice.variantId)
            position=retainedPosition()
            triedVariants.clear();sources=sources.toMutableList().apply{set(recovery.index,source)}
            loadCurrent(R.string.player_switching);return true
        }
        if(type==C.TRACK_TYPE_TEXT)subtitleChoice=if(choice==null)SubtitlePolicy.OFF else SubtitlePolicy.ON
        if(type==C.TRACK_TYPE_VIDEO)qualityHeight=choice?.format?.height?.coerceAtLeast(0)?:0
        if(type==C.TRACK_TYPE_AUDIO||type==C.TRACK_TYPE_TEXT){
            val language=PlaybackPreferencePolicy.normalizedLanguage(choice?.format?.language)
            if(choice!=null&&language.matches(Regex("[a-z]{2,3}"))&&language!="und")sessionLanguages[type]=TrackLanguage(language,choice.format.roleFlags)
            else sessionLanguages.remove(type)
        }
        if(choice==null)manual.remove(type)else manual[type]=choice.group to choice.index
        player?.currentTracks?.let(::applySafeTracks);event("track-selection")
        return true
    }
    fun clearSessionTracks(){
        mainThread();manual.clear();sessionLanguages.clear();subtitleChoice=null
    }
    private fun automaticVideo()=qualityHeight==0&&manual[C.TRACK_TYPE_VIDEO]==null
    private fun autoAllowed(f:Format)=PlaybackPreferencePolicy.autoVideoAllowed(f.height,f.frameRate,configuredSettings.copy(preferredHeight=if(automaticVideo())0 else qualityHeight.coerceAtLeast(1)))
    private fun applySafeTracks(tracks:Tracks):Boolean {
        val s=selector?:return false
        if(qualityHeight>0&&manual[C.TRACK_TYPE_VIDEO]==null&&tracks.groups.any{it.type==C.TRACK_TYPE_VIDEO}&&tracks.groups.filter{it.type==C.TRACK_TYPE_VIDEO}.none{g->(0 until g.length).any{g.getTrackFormat(it).height==qualityHeight&&device.allows(g.getTrackFormat(it),g.isTrackSupported(it))}})qualityHeight=0
        val b=s.buildUponParameters().setPreferredAudioLanguages(*listOf(audioLanguage,configuredSettings.secondAudio).filter{it.isNotBlank()}.toTypedArray())
            .setPreferredTextLanguages(textLanguage).setTrackTypeDisabled(C.TRACK_TYPE_TEXT,!textEnabled)
            .clearVideoSizeConstraints().setMaxVideoFrameRate(if(automaticVideo()&&configuredSettings.autoMaxFps>0)configuredSettings.autoMaxFps else Int.MAX_VALUE)
        if(automaticVideo()&&configuredSettings.autoMaxHeight>0)b.setMaxVideoSize(Int.MAX_VALUE,configuredSettings.autoMaxHeight)
        var chosenAudio:String?=null
        for(type in listOf(C.TRACK_TYPE_VIDEO,C.TRACK_TYPE_AUDIO,C.TRACK_TYPE_TEXT)){
            b.clearOverridesOfType(type)
            val groups=tracks.groups.filter{it.type==type}
            var eligible=groups.associateWith{g->(0 until g.length).filter{device.allows(g.getTrackFormat(it),g.isTrackSupported(it))&&
                (type!=C.TRACK_TYPE_VIDEO||!automaticVideo()||autoAllowed(g.getTrackFormat(it)))}}
            if(type==C.TRACK_TYPE_TEXT)eligible=eligible.mapValues{(g,indices)->indices.filter{i->
                PlaybackPreferencePolicy.subtitleAllowed(subtitlePolicy,chosenAudio,g.getTrackFormat(i).selectionFlags and C.SELECTION_FLAG_FORCED!=0)}}
            val wanted=manual[type]?.takeIf{(group,index)->eligible.entries.any{it.key.mediaTrackGroup==group&&index in it.value}}
            val lang=if(type==C.TRACK_TYPE_AUDIO)audioLanguage else textLanguage
            fun language(value:String?)=PlaybackPreferencePolicy.matches(value,lang)
            val role=sessionLanguages[type]?.role?:if(type==C.TRACK_TYPE_AUDIO)configuredSettings.audioRole else configuredSettings.textRole
            fun preferredGroup()=groups.firstOrNull{g->eligible.getValue(g).any{index->val f=trackFormat(g,index);language(f.language)&&f.roleFlags==role}}
                ?:groups.firstOrNull{g->eligible.getValue(g).any{language(trackFormat(g,it).language)}}
            val group=if(wanted!=null)groups.first{it.mediaTrackGroup==wanted.first}
                else if(type==C.TRACK_TYPE_VIDEO)groups.filter{eligible.getValue(it).isNotEmpty()}.maxByOrNull{g->
                    val heights=eligible.getValue(g).map{g.getTrackFormat(it).height}
                    if(qualityHeight>0)heights.filter{it in 1..qualityHeight}.maxOrNull()?:-(heights.filter{it>0}.minOrNull()?:Int.MAX_VALUE) else heights.maxOrNull()?:-1}
                else if(type==C.TRACK_TYPE_TEXT)preferredGroup()
                else (if(preferSourceAudio)null else preferredGroup())
                    ?:(if(!preferSourceAudio)groups.firstOrNull{g->eligible.getValue(g).any{PlaybackPreferencePolicy.matches(trackFormat(g,it).language,configuredSettings.secondAudio)}}else null)
                    ?:groups.firstOrNull{it.isSelected&&eligible.getValue(it).isNotEmpty()}?:groups.firstOrNull{eligible.getValue(it).isNotEmpty()}
            for(g in groups){
                var indices=if(g==group)eligible.getValue(g)else emptyList()
                if(wanted!=null&&g.mediaTrackGroup==wanted.first)indices=listOf(wanted.second)
                else if(type==C.TRACK_TYPE_VIDEO&&qualityHeight>0&&indices.isNotEmpty()){
                    val best=indices.map{g.getTrackFormat(it).height}.filter{it in 1..qualityHeight}.maxOrNull()?:indices.map{g.getTrackFormat(it).height}.filter{it>0}.minOrNull()
                    if(best!=null)indices=indices.filter{g.getTrackFormat(it).height==best}
                }else if(type!=C.TRACK_TYPE_VIDEO&&!(type==C.TRACK_TYPE_AUDIO&&preferSourceAudio)&&indices.any{language(trackFormat(g,it).language)})indices=indices.filter{language(trackFormat(g,it).language)}
                if(wanted==null&&role!=null&&indices.any{g.getTrackFormat(it).roleFlags==role})indices=indices.filter{g.getTrackFormat(it).roleFlags==role}
                if(type==C.TRACK_TYPE_AUDIO&&indices.isNotEmpty())chosenAudio=trackFormat(g,indices.first()).language
                b.addOverride(TrackSelectionOverride(g.mediaTrackGroup,indices))
            }
        }
        val p=b.build();if(p==s.parameters)return false
        s.parameters=p;return true
    }
    fun sourceChoices():List<Pair<String,Boolean>> {mainThread();return originals.mapIndexed{i,s->s.optString("label") to (i==recovery.index)}}
    data class SourceEntry(val id:String,val label:String,val selected:Boolean,val state:String="untried",val reason:String="")
    private val sourceStates=mutableMapOf<String,Pair<String,String>>()
    private fun sourceState(state:String,reason:String=""){originals.getOrNull(recovery.index)?.optString("id")?.let{sourceStates[it]=state to reason}}
    fun sourceEntries():List<SourceEntry>{mainThread();return originals.mapIndexed{i,s->
        val id=s.optString("id");val status=sourceStates[id]
        SourceEntry(id,s.optString("label"),i==recovery.index,if(i==recovery.index&&firstFrame&&status?.first!="failed")if(player?.playWhenReady==true)"playing"else "paused"else status?.first?:"untried",status?.second.orEmpty())}}
    fun chooseSource(id:String)=chooseSource(originals.indexOfFirst{it.optString("id")==id})
    fun hasPreviousSource()=previousSource?.let{id->originals.any{it.optString("id")==id}}==true
    fun returnToPrevious()=previousSource?.let(::chooseSource)==true
    fun setSpeed(value:Float){
        mainThread()
        speed=value.coerceIn(0.5f,2f)
        player?.setPlaybackSpeed(speed)
    }
    fun markLoop():Boolean {
        val p=player?.takeIf{it.isCurrentMediaItemSeekable&&it.duration>0}?:return false
        val position=p.currentPosition
        val a=loopStart
        if(a==null||loopEnd!=null){loopStart=position;loopEnd=null;return true}
        if(position-a<1000L)return false
        loopEnd=position;p.seekTo(a);return true
    }
    fun clearLoop(){loopStart=null;loopEnd=null}
    fun appendCandidates(candidates:List<JSONObject>,pending:Boolean){
        mainThread();discoveryPending=pending
        val added=candidates.filter{c->originals.none{it.optString("id")==c.optString("id")}}.distinctBy{it.optString("id")}.take((1024-originals.size).coerceAtLeast(0))
        val first=sources.size
        if(added.isNotEmpty()){originals=originals+added.map{JSONObject(it.toString())};sources=sources+added.map{JSONObject(it.toString())};recovery.extend(sources.size)}
        if(waitingForSources){
            val next=if(automaticSources&&crossSiteSources&&!suspended)(first until sources.size).firstOrNull{candidateAllowed(originals[it])}else null
            if(next!=null){waitingForSources=false;recovering=false;recovery.select(next);if(player==null)createEngine();switchAutomatically()}
            else if(!pending||!automaticSources||!crossSiteSources)stopAfterFailure(R.string.player_source_failed)
        }
    }
    fun chooseSource(index:Int):Boolean {
        mainThread();if(index !in sources.indices)return false
        if(recovery.index!=index)previousSource=originals.getOrNull(recovery.index)?.optString("id")
        position=retainedPosition()
        automaticSwitchPending=false
        recovery.select(index);triedVariants.clear();terminal=false;terminalError=null;recovering=false;waitingForSources=false
        // A previously resolved signed URL must be refreshed when the user returns to it.
        if(originals[index].has("lazyOptionId"))sources=sources.toMutableList().apply{set(index,JSONObject(originals[index].toString()))}
        if(player==null)createEngine()
        loadCurrent(R.string.player_switching);return true
    }
    fun start(candidates: List<JSONObject>, http: OkHttpClient, fixture: String? = null, lookup:SourceLookup?=null, resumePositionMs:Long=0) {
        mainThread(); val oldBuffer=sessionBuffer;stopPlayback();if(oldBuffer!=configuredSettings.buffer)destroyEngine();sessionBuffer=configuredSettings.buffer
        previousSource=null;currentSourceId=null;clearLoop();setSpeed(1f)
        require(candidates.isNotEmpty()) { "No playback source" }
        // Bound malformed input without the old 16-source truncation.
        sources = candidates.take(1024).map { JSONObject(it.toString()) }
        sourceStates.clear();triedVariants.clear();originals=sources.map{JSONObject(it.toString())};refreshed.clear();refreshAt.clear();refreshes=0;endedNotified=false
        sourceLookup=lookup;discoveryPending=false;waitingForSources=false
        // Cookies and measured header policy are shared, execution/pool lifetime is owned here.
        // Closing a parser/JS runtime must not shut down active segment downloads.
        client = http.newBuilder().dispatcher(okhttp3.Dispatcher())
            .connectionPool(okhttp3.ConnectionPool(3, 1, TimeUnit.MINUTES)).build()
        fixtureBase = fixture; recovery = PlaybackRecovery(sources.size)
        position = resumePositionMs.coerceAtLeast(0); knownDuration=0; wantedToPlay = true; suspended = false; terminal = false
        terminalError = null; lastFailure = null; lastFailureSummary=null; lastFailurePosition=null; switches = 0; restarts = 0; enginesCreated = 0; engineInstancesUsed = 0
        rebufferCount = 0; rebufferMs = 0; droppedFrames = 0; audioUnderruns = 0; transferBytes = 0; transferMs = 0
        events.clear()
        if (player == null) createEngine() else {
            engineInstancesUsed++; event("reuse-foreground-engine")
            listener.onEngineChanged(player); handler.postDelayed(ticker, 500)
        }
        loadCurrent()
    }
    private fun createEngine() {
        val selector = DefaultTrackSelector(context).apply {
            parameters = buildUponParameters()
                // Some real masters say AVC High while their SPS is Main/Baseline. Permit
                // Media3's lowest-quality capability probe; validate the actual input below.
                .setExceedRendererCapabilitiesIfNecessary(true)
                .setExceedVideoConstraintsIfNecessary(false)
                // Resolution, frame rate and bitrate have no application ceiling.
                .clearVideoSizeConstraints().clearViewportSizeConstraints()
                .setMaxVideoFrameRate(Int.MAX_VALUE).setMaxVideoBitrate(Int.MAX_VALUE)
                .setPreferredAudioLanguages(audioLanguage, "tr", "tur")
                .setPreferredAudioMimeTypes(MimeTypes.AUDIO_AAC, MimeTypes.AUDIO_MPEG)
                .setPreferredTextLanguages(textLanguage, "tr", "tur").setSelectUndeterminedTextLanguage(false)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT,!textEnabled)
                .setTunnelingEnabled(false).build()
        }
        this.selector=selector
        val renderer = DefaultRenderersFactory(context).setEnableDecoderFallback(true)
        val buffer=sessionBuffer
        val load = DefaultLoadControl.Builder().setBufferDurationsMs(buffer.minMs,buffer.maxMs,buffer.startMs,buffer.restartMs)
            .setTargetBufferBytes(bufferTargetBytes).setBackBuffer(0, false)
            .setPrioritizeTimeOverSizeThresholds(false).build()
        val bandwidth = DefaultBandwidthMeter.Builder(context).setInitialBitrateEstimate(1_000_000).build()
        player = ExoPlayer.Builder(context, renderer).setTrackSelector(selector).setLoadControl(load)
            .setBandwidthMeter(bandwidth).setSeekBackIncrementMs(10000).setSeekForwardIncrementMs(10000)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true).build().also { p ->
                p.setPlaybackSpeed(speed)
                p.setForegroundMode(true)
                p.addListener(object : Player.Listener {
                    override fun onPlayWhenReadyChanged(playWhenReady:Boolean,reason:Int){
                        if(active&&attemptPrepared&&p===player)wantedToPlay=playWhenReady
                    }
                    override fun onTracksChanged(tracks: Tracks) {
                        if (!active || p !== player || tracks != p.currentTracks) return
                        val constrained=applySafeTracks(tracks)
                        lastTracks = JSONArray()
                        for (g in tracks.groups) for (i in 0 until g.length) {
                            val f = g.getTrackFormat(i)
                            if (lastTracks.length() < 32) lastTracks.put(objectOf("type" to g.type, "mime" to f.sampleMimeType, "codecs" to f.codecs,
                                "language" to f.language, "selected" to g.isTrackSelected(i), "supported" to g.isTrackSupported(i),
                                "width" to f.width, "height" to f.height, "frameRate" to f.frameRate, "bitrate" to f.bitrate,"roleFlags" to f.roleFlags))
                        }
                        if (tracks.groups.isEmpty() || p.playbackState == Player.STATE_IDLE) return
                        listener.onTracksAvailable()
                        if(tracks.groups.any{it.type==C.TRACK_TYPE_AUDIO}&&trackChoices(C.TRACK_TYPE_AUDIO).isEmpty()){
                            fail(PlaybackRecovery.Failure.AUDIO,"No device-supported audio track",R.string.player_audio_unsupported);return
                        }
                        if(tracks.groups.any{it.type==C.TRACK_TYPE_VIDEO}&&trackChoices(C.TRACK_TYPE_VIDEO).isEmpty()){
                            fail(PlaybackRecovery.Failure.VIDEO,"No device-supported video track",R.string.player_video_unsupported);return
                        }
                        if(constrained)return
                        if (tracks.groups.none { it.type == C.TRACK_TYPE_VIDEO && it.isSelected })
                            fail(PlaybackRecovery.Failure.VIDEO, "No supported video track", R.string.player_video_unsupported)
                        else if (tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO } && tracks.groups.none { it.type == C.TRACK_TYPE_AUDIO && it.isSelected })
                            fail(PlaybackRecovery.Failure.AUDIO, "No supported audio track", R.string.player_audio_unsupported)
                    }
                    override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                        if (attemptPrepared && new.mediaItem?.mediaId == "attempt-$attempt" && old.periodIndex != new.periodIndex &&
                            sources.getOrNull(recovery.index)?.has("followingParts") == true) {
                            listener.onMessage(R.string.player_source, label())
                        }
                        if (reason == Player.DISCONTINUITY_REASON_SEEK&&attemptPrepared&&new.mediaItem?.mediaId=="attempt-$attempt") {
                            position=new.positionMs.coerceAtLeast(0)
                            val now=SystemClock.elapsedRealtime()
                            guard.reset(now,position,p.videoDecoderCounters?.renderedOutputBufferCount?:0)
                            guard.deferFailuresUntil(now+MEDIA3_SEEK_LOAD_GRACE_MS)
                        }
                    }
                    override fun onPlaybackStateChanged(state: Int) {
                        if(!active||p!==player||p.playbackState!=state)return
                        val now = SystemClock.elapsedRealtime()
                        if (state == Player.STATE_BUFFERING && firstFrame && rebufferStarted == 0L) { rebufferCount++; rebufferStarted = now; event("rebuffer") }
                        if (state != Player.STATE_BUFFERING) finishRebuffer()
                        if(state==Player.STATE_ENDED&&loopEnd!=null&&loopStart!=null&&p.isCurrentMediaItemSeekable){
                            p.seekTo(checkNotNull(loopStart));p.play();return
                        }
                        if(state==Player.STATE_ENDED&&attemptPrepared&&!endedNotified){
                            if(!firstFrame){fail(PlaybackRecovery.Failure.FORMAT,"Source ended without displaying video",R.string.player_no_picture);return}
                            endedNotified=true;val endedAttempt=attempt;event("ended")
                            handler.post{if(active&&p===player&&attempt==endedAttempt&&p.playbackState==Player.STATE_ENDED)listener.onEnded()}
                        }
                    }
                })
                p.addAnalyticsListener(object : AnalyticsListener {
                    private fun belongs(time:AnalyticsListener.EventTime):Boolean {
                        if(!active||p!==player||!attemptPrepared)return false
                        val id=if(time.timeline.isEmpty)p.currentMediaItem?.mediaId else time.timeline.getWindow(time.windowIndex,Timeline.Window()).mediaItem.mediaId
                        return id=="attempt-$attempt"
                    }
                    override fun onLoadStarted(time: AnalyticsListener.EventTime, info: LoadEventInfo, data: MediaLoadData) {
                        if (belongs(time) && data.dataType == C.DATA_TYPE_MEDIA && data.trackType != C.TRACK_TYPE_TEXT)
                            mediaLoads[info.loadTaskId] = info.dataSpec.uri
                    }
                    override fun onLoadCompleted(time: AnalyticsListener.EventTime, info: LoadEventInfo, data: MediaLoadData) {
                        mediaLoads.remove(info.loadTaskId)
                    }
                    override fun onLoadCanceled(time: AnalyticsListener.EventTime, info: LoadEventInfo, data: MediaLoadData) {
                        mediaLoads.remove(info.loadTaskId)
                    }
                    override fun onLoadError(time: AnalyticsListener.EventTime, info: LoadEventInfo, data: MediaLoadData,
                        error: java.io.IOException, canceled: Boolean) {
                        if (canceled) mediaLoads.remove(info.loadTaskId)
                    }
                    override fun onRenderedFirstFrame(time:AnalyticsListener.EventTime,output:Any,renderTimeMs:Long){
                        if(!belongs(time))return
                        val fresh=!firstFrame
                        if(fresh)firstFrameMs=SystemClock.elapsedRealtime()-attemptStartedMs
                        firstFrame=true;attemptHadProgress=true;guard.reset(SystemClock.elapsedRealtime(),p.currentPosition)
                        if(p.duration>0)knownDuration=p.duration
                        if(fresh){
                            listener.onFirstFrame()
                            listener.onMessage(if(automaticSwitchPending&&p.playWhenReady)R.string.player_switch_success else R.string.player_source,label())
                            automaticSwitchPending=false
                        }
                        refreshed.remove(recovery.index)
                    }
                    override fun onPlayerError(time:AnalyticsListener.EventTime,error:PlaybackException) {
                        // One ExoPlayer is reused. A previous decoder can report its error
                        // after the next source was queued; EventTime identifies its media item.
                        if(!belongs(time)||p.playerError!==error){event("obsolete-player-error",error.errorCodeName);return}
                        val causes = generateSequence<Throwable>(error) { it.cause }.take(8).toList()
                        httpCode = causes.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
                        val reason = when {
                            httpCode != null -> PlaybackRecovery.Failure.HTTP
                            error.errorCode in 4000..4999 -> PlaybackRecovery.Failure.DECODER
                            error.errorCode in 3000..3999 -> PlaybackRecovery.Failure.FORMAT
                            else -> PlaybackRecovery.Failure.NETWORK
                        }
                        val userMessage=when(error.errorCode){
                            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES->R.string.player_failure_unsupported_device
                            else->R.string.player_source_failed
                        }
                        fail(reason, (error.errorCodeName + ": " + causes.joinToString(" | ") { it.javaClass.simpleName + ": " + it.message }).take(1600), userMessage)
                    }
                    override fun onVideoInputFormatChanged(time: AnalyticsListener.EventTime, format: Format, reuse: DecoderReuseEvaluation?) {
                        if (!active || p !== player || time.timeline.isEmpty) return
                        val window = Timeline.Window()
                        time.timeline.getWindow(time.windowIndex, window)
                        if (window.mediaItem.mediaId != "attempt-$attempt") return
                        if(automaticVideo()&&!autoAllowed(format)){
                            fail(PlaybackRecovery.Failure.VIDEO,"Actual format exceeds automatic quality limit",R.string.player_quality_limit);return
                        }
                        videoCodec = format.codecs
                        // Use the actual input format when available: manifests can mislabel Hi10 as High.
                        val mime = format.sampleMimeType ?: return
                        val deviceAllowed=device.allows(format,true,true)
                        if (!deviceAllowed && device.allowsReportedSizeForHigh10Trial(format, videoDecoder)) {
                            // Some hardware decoders render High 10 despite omitting the profile
                            // in their declaration. Keep the SPS and watchdog checks.
                            videoCapabilityProbe = "avc-high10-runtime"
                            event("avc-high10-runtime", format.codecs.orEmpty())
                            return
                        }
                        if(!deviceAllowed){
                            fail(PlaybackRecovery.Failure.VIDEO,"Device video/HDR capability rejected",R.string.player_video_unsupported);return
                        }
                        val supported = runCatching {
                            val decoders = MediaCodecUtil.getDecoderInfos(mime, false, false)
                            if (decoders.any { it.isFormatSupported(context, format) }) true
                            else {
                                val bounded = if (mime == MimeTypes.VIDEO_H264) AvcLevelProbe.boundedCodec(format.codecs, format.width, format.height, format.frameRate) else null
                                val probe = bounded != null && decoders.any { it.isFormatSupported(context, format.buildUpon().setCodecs(bounded).build()) }
                                if (probe) { videoCapabilityProbe = "avc-level"; event("avc-level-probe", format.codecs + " -> " + bounded) }
                                probe
                            }
                        }.getOrNull()
                        if(supported==false&&mime==MimeTypes.VIDEO_H264&&deviceAllowed){
                            // Keep the real SPS/profile. Some legacy platform declarations omit
                            // 8-bit High/Main even though their native decoder can render them.
                            // Decoder errors and the first-frame watchdog still bound this probe.
                            videoCapabilityProbe="avc-8bit-runtime";event("avc-8bit-runtime",format.codecs.orEmpty())
                        }else if (supported == false) fail(PlaybackRecovery.Failure.VIDEO, "Unsupported actual video format: $mime/${format.codecs}", R.string.player_video_unsupported)
                    }
                    override fun onVideoDecoderInitialized(time: AnalyticsListener.EventTime, name: String, timestamp: Long, duration: Long) { if(belongs(time))videoDecoder = name }
                    override fun onBandwidthEstimate(time: AnalyticsListener.EventTime, elapsedMs: Int, bytes: Long, bitrate: Long) { transferBytes += bytes; transferMs += elapsedMs }
                    override fun onDroppedVideoFrames(time: AnalyticsListener.EventTime, count: Int, elapsedMs: Long) { droppedFrames += count }
                    override fun onAudioUnderrun(time: AnalyticsListener.EventTime, size: Int, sizeMs: Long, elapsedMs: Long) { audioUnderruns++ }
                })
            }
        enginesCreated++; engineInstancesUsed++; listener.onEngineChanged(player)
        handler.removeCallbacks(ticker); handler.postDelayed(ticker, 500)
    }
    private fun partCount() = 1 + (sources.getOrNull(recovery.index)?.optJSONArray("followingParts")?.length() ?: 0)
    private fun partNumber() = (1 + (player?.currentPeriodIndex ?: 0)).coerceIn(1, partCount())
    private fun label():String {
        val source = sources.getOrNull(recovery.index)?.optString("label").orEmpty()
        return if (partCount() > 1 && attemptPrepared) context.getString(R.string.player_part_number, partNumber(), partCount()) else source
    }
    private fun loadCurrent(message: Int = R.string.player_preparing) {
        subtitleFiles=emptyMap();navigation=PlaybackNavigation.empty;previewFactory=null
        val p = player ?: return
        handler.removeCallbacks(ticker);handler.postDelayed(ticker,500)
        val available=PlaybackVariants.all(sources[recovery.index]).filter{device.allows(PlaybackVariants.format(it),true)}
        if(qualityHeight>0&&available.isNotEmpty()&&available.none{it.optInt("height")==qualityHeight})qualityHeight=0
        val source = PlaybackVariants.prepare(sources[recovery.index],qualityHeight){device.allows(PlaybackVariants.format(it),true)&&(!automaticVideo()||autoAllowed(PlaybackVariants.format(it)))}
        sources=sources.toMutableList().apply{set(recovery.index,source)}
        sourceState(if(source.optString("url").isBlank())"resolving"else "ready")
        manual.clear();endedNotified=false
        attempt++; val token = attempt
        mediaLoads.clear()
        finishLookup(cancel=true)
        recovering = false; firstFrame = false; firstFrameMs = null; attemptPrepared=false; attemptStartedMs = SystemClock.elapsedRealtime()
        attemptHadProgress = false; headerVariant = null; httpCode = null; videoCodec = null; videoDecoder = null; videoCapabilityProbe = null
        lastTracks = JSONArray(); guard.reset(SystemClock.elapsedRealtime(), position)
        if(!candidateAllowed(originals[recovery.index])){fail(PlaybackRecovery.Failure.FORMAT,"Source disabled",R.string.player_source_disabled);return}
        if(PlaybackVariants.all(source).isNotEmpty()&&automaticVideo()&&PlaybackVariants.all(source).none{device.allows(PlaybackVariants.format(it),true)&&autoAllowed(PlaybackVariants.format(it))}){
            fail(PlaybackRecovery.Failure.VIDEO,"Automatic quality limit",R.string.player_quality_limit);return
        }
        if(source.optString("url").isBlank() && source.has("lazyOptionId")) {
            val lookup=sourceLookup
            if(lookup==null){fail(PlaybackRecovery.Failure.FORMAT,"No source resolver",R.string.player_source_failed);return}
            resolving=true;p.stop();p.clearMediaItems()
            listener.onMessage(R.string.player_preparing,label());event("resolve-selected",source.optString("lazyOptionId"))
            fun resolved(resolved:JSONObject?,error:Throwable?){
                handler.post {
                    if(attempt!=token || suspended || terminal || !active || !resolving)return@post
                    finishLookup(cancel=false)
                    if(error!=null || resolved==null){fail(PlaybackRecovery.Failure.FORMAT,"Resolve: "+(error?.message?:"No source"),R.string.player_source_failed,
                        explanation=error?.let(listener::describeResolutionError))}
                    else {
                        sources=sources.toMutableList().apply{set(recovery.index,JSONObject(resolved.toString()))}
                        loadCurrent(message)
                    }
                }
            }
            lookupDeadline=Runnable{
                if(attempt==token&&!suspended&&!terminal&&active&&resolving){
                    finishLookup(cancel=true)
                    fail(PlaybackRecovery.Failure.NETWORK,"Source resolution timed out",R.string.player_source_failed,
                        explanation=context.getString(R.string.player_failure_timeout))
                }
            }.also{handler.postDelayed(it,resolutionTimeoutMs)}
            try{pendingLookup=lookup.resolve(JSONObject(source.toString()),::resolved)}
            catch(error:Exception){resolved(null,error)}
            return
        }
        val originalUrl = source.optString("url").toHttpUrlOrNull()
        if(PlaybackVariants.all(source).isNotEmpty()&&PlaybackVariants.all(source).none{device.allows(PlaybackVariants.format(it),true)}){
            fail(PlaybackRecovery.Failure.VIDEO,"No device-supported video variant",R.string.player_video_unsupported);return
        }
        val url = fixtureBase?.let { "$it/media/master.m3u8" } ?: originalUrl?.toString()
        if (url == null || originalUrl?.scheme !in listOf("http", "https")) { fail(PlaybackRecovery.Failure.FORMAT, "Invalid media URL", R.string.player_source_failed); return }
        val files=mutableMapOf<String,SubtitleFile>()
        fun preparePart(part:JSONObject,address:String,ordinal:Int): Pair<MediaItem, androidx.media3.exoplayer.source.MediaSource> {
            val original = checkNotNull(part.optString("url").toHttpUrlOrNull())
            val headers = TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER).apply {
                put("Accept", "*/*")
                part.optString("referer").takeIf { it.isNotBlank() && it != "null" }?.let { put("Referer", it) }
                put("User-Agent", part.optString("userAgent").takeIf { it.isNotBlank() && it != "null" }
                    ?: SiteHttpPolicy.defaultUserAgent(original))
                part.optString("cookie").takeIf { it.isNotBlank() && it != "null" }?.let { put("Cookie", it) }
                part.optJSONObject("headers")?.let { extra -> extra.keys().forEach { key -> put(key, extra.getString(key)) } }
            }
            val http = PlaybackHttpPolicy.client(part, checkNotNull(client)) { value ->
                handler.post { if (token == attempt) headerVariant = value }
            }.newBuilder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS)
                .writeTimeout(12, TimeUnit.SECONDS).callTimeout(0, TimeUnit.MILLISECONDS).build()
            val sessionHttp=PlaybackRequestSessions.client(source,http)
            val ds = OkHttpDataSource.Factory(NetworkPermissionGate.client(sessionHttp,"playback")).setDefaultRequestProperties(headers)
                .setTransferListener(object : TransferListener {
                    private val last = java.util.concurrent.atomic.AtomicLong()
                    override fun onTransferInitializing(source: DataSource, spec: DataSpec, network: Boolean) {}
                    override fun onTransferStart(source: DataSource, spec: DataSpec, network: Boolean) {}
                    override fun onTransferEnd(source: DataSource, spec: DataSpec, network: Boolean) {}
                    override fun onBytesTransferred(source: DataSource, spec: DataSpec, network: Boolean, bytes: Int) {
                        if (!network || bytes <= 0) return
                        val now = SystemClock.elapsedRealtime()
                        val previous = last.get()
                        if (now - previous < 250 || !last.compareAndSet(previous, now)) return
                        handler.post {
                            if (token == attempt && p === player && !suspended && !terminal &&
                                p.playbackState == Player.STATE_BUFFERING && mediaLoads.values.any { it == spec.uri })
                                guard.mediaProgress(now)
                        }
                    }
                })
            if (ordinal == 0) previewFactory=ds
            val factory = DefaultMediaSourceFactory(ds).setLoadErrorHandlingPolicy(PlaybackLoadPolicy())
            val mime = when {
                fixtureBase!=null || part.optString("type")=="hls" -> MimeTypes.APPLICATION_M3U8
                part.optString("type")=="mp4" -> MimeTypes.VIDEO_MP4
                part.optString("type")=="webm" -> MimeTypes.VIDEO_WEBM
                part.optString("type")=="dash" -> MimeTypes.APPLICATION_MPD
                else -> null
            }
            val subtitles=part.optJSONArray("subtitles")?.let{list->(0 until list.length()).mapNotNull{i->
                val sub=list.optJSONObject(i)?:return@mapNotNull null
                val uri=sub.optString("url").toHttpUrlOrNull()?:return@mapNotNull null
                val androidUri=android.net.Uri.parse(uri.toString())
                val id=if(ordinal==0)"fm-sidecar:$token:$i" else "fm-sidecar:$token:$ordinal:$i"
                val fileMime=if(sub.optString("format")=="srt")MimeTypes.APPLICATION_SUBRIP else MimeTypes.TEXT_VTT
                if(sub.optString("format") in setOf("srt","vtt","webvtt"))files[id]=SubtitleFile(id,androidUri,fileMime,ds)
                MediaItem.SubtitleConfiguration.Builder(androidUri)
                    .setMimeType(fileMime).setId(id)
                    .setLanguage(sub.optString("language").ifBlank{sub.optString("lang")}).setLabel(sub.optString("label")).build()
            }}?:emptyList()
            val item = MediaItem.Builder().setMediaId("attempt-$token").setUri(address).setMimeType(mime)
                .setSubtitleConfigurations(subtitles).build()
            return item to PlaybackMediaSources.create(part, factory, item)
        }
        navigation=PlaybackNavigation.read(source)
        listener.onActiveSource(source)
        val activeId=source.optString("id")
        if(currentSourceId!=null&&currentSourceId!=activeId)previousSource=currentSourceId
        currentSourceId=activeId
        val (item, first) = preparePart(source, url, 0)
        val following = source.optJSONArray("followingParts")
        val mediaSource = if (following == null) first else {
            val builder = androidx.media3.exoplayer.source.ConcatenatingMediaSource2.Builder()
                .setMediaItem(item).add(first)
            for (i in 0 until following.length()) {
                val part = following.getJSONObject(i)
                builder.add(preparePart(part, part.getString("url"), i + 1).second)
            }
            builder.build()
        }
        subtitleFiles=files
        event("prepare", source.optString("id")); listener.onMessage(message, label())
        attemptPrepared=true
        // Flush the previous decoder before preparing a different attempt, without
        // replacing the player or losing the resume point captured above.
        p.stop()
        p.setMediaSource(mediaSource, position); p.prepare(); p.playWhenReady = wantedToPlay
    }
    private fun finishRebuffer() {
        if (rebufferStarted != 0L) { rebufferMs += SystemClock.elapsedRealtime() - rebufferStarted; rebufferStarted = 0;event("rebuffer-end") }
    }
    private fun retainedPosition():Long {
        val p=player?:return position
        if(!attemptPrepared||p.currentMediaItem?.mediaId!="attempt-$attempt")return position
        return if(firstFrame)p.currentPosition.coerceAtLeast(0)else maxOf(position,p.currentPosition)
    }
    fun durationMs():Long=player?.duration?.takeIf{it>0&&attemptPrepared&&firstFrame}?:knownDuration
    private fun parkFailedAttempt(){
        knownDuration=durationMs()
        attemptPrepared=false;firstFrame=false
        handler.removeCallbacks(ticker)
        player?.let{it.stop();it.clearMediaItems()}
    }
    private fun stopAfterFailure(userMessage:Int){
        listener.onActiveSource(null)
        waitingForSources=false;terminal=true;recovering=false;terminalError=lastFailure
        automaticSwitchPending=false
        parkFailedAttempt()
        listener.onMessage(userMessage,label())
        listener.onSourcesExhausted(lastFailureSummary?:context.getString(R.string.player_source_failed))
    }
    private fun switchAutomatically() {
        automaticSwitchPending=true
        switches++
        loadCurrent(R.string.player_switching)
    }
    private fun fail(reason: PlaybackRecovery.Failure, message: String, userMessage: Int, explanation: String? = null) {
        if (recovering || suspended || terminal || !active) return
        recovering = true; val token = attempt
        val summary=explanation?:when(reason){
            PlaybackRecovery.Failure.HTTP->httpCode?.let{PlaybackFailureText.http(context,it)}?:context.getString(R.string.player_failure_http)
            PlaybackRecovery.Failure.NETWORK->context.getString(R.string.player_failure_network)
            PlaybackRecovery.Failure.FORMAT->if(userMessage==R.string.player_source_failed)context.getString(R.string.player_failure_format)else context.getString(userMessage)
            PlaybackRecovery.Failure.DECODER->context.getString(if(userMessage==R.string.player_source_failed)R.string.player_failure_decoder else userMessage)
            else->context.getString(userMessage)
        }
        lastFailureSummary=summary;sourceState("failed",summary)
        lastFailure = message; event("failure", reason.name + ": " + message)
        // Zero while a new media source is preparing must not erase a valid resume point.
        position=retainedPosition()
        lastFailurePosition=position
        handler.post {
            if (attempt != token || suspended || terminal || !active) return@post
            finishRebuffer()
            val now=SystemClock.elapsedRealtime()
            if(reason==PlaybackRecovery.Failure.HTTP&&httpCode in listOf(401,403,404,410)&&sourceLookup!=null&&
                originals.getOrNull(recovery.index)?.has("lazyOptionId")==true&&refreshes<16&&
                recovery.index !in refreshed&&now-(refreshAt[recovery.index]?:-60000)>=30000){
                refreshed.add(recovery.index);refreshAt[recovery.index]=now;refreshes++
                sources=sources.toMutableList().apply{set(recovery.index,JSONObject(originals[recovery.index].toString()))}
                event("refresh-expired-source");loadCurrent(R.string.player_refreshing);return@post
            }
            val currentSource=sources[recovery.index]
            if(automaticSources&&automaticVideo()&&PlaybackVariants.all(currentSource).isNotEmpty()){
                val sourceId=currentSource.optString("id")
                triedVariants.add(sourceId+"|"+currentSource.optString("variantId"))
                val tried=triedVariants.filter{it.startsWith(sourceId+"|")}.map{it.substringAfterLast('|')}.toSet()
                val allowed:(JSONObject)->Boolean={val format=PlaybackVariants.format(it);device.allows(format,true)&&autoAllowed(format)}
                val congested=reason==PlaybackRecovery.Failure.NETWORK||reason==PlaybackRecovery.Failure.STALL||reason==PlaybackRecovery.Failure.STARTUP
                val fallback=if(congested)PlaybackVariants.lowerBitrate(currentSource,tried,
                    if(transferMs>0)transferBytes*5600/transferMs else 700_000,allowed)
                    else PlaybackVariants.fallback(currentSource,tried,allowed)
                if(fallback!=null){
                    sources=sources.toMutableList().apply{set(recovery.index,fallback)};restarts++
                    event("combined-source-fallback");loadCurrent(R.string.player_retrying);return@post
                }
            }
            val currentSite=originals[recovery.index].optString("id").substringBefore('|')
            val action=recovery.failed(reason,attemptHadProgress,automaticSources){index->
                val option=originals[index]
                candidateAllowed(option)&&(crossSiteSources||option.optString("id").substringBefore('|')==currentSite)
            }
            when (action) {
                PlaybackRecovery.Action.RETRY -> { restarts++; loadCurrent(R.string.player_retrying) }
                PlaybackRecovery.Action.NEXT -> switchAutomatically()
                PlaybackRecovery.Action.STOP -> {
                    if(automaticSources&&crossSiteSources&&discoveryPending){
                        waitingForSources=true;parkFailedAttempt()
                        listener.onMessage(R.string.player_waiting_sources,label());return@post
                    }
                    stopAfterFailure(userMessage)
                }
            }
        }
    }
    fun suspendPlayback() {
        mainThread()
        if (!active) { destroyEngine(); return }
        if (suspended) return
        position=retainedPosition()
        suspended = true; attempt++; finishLookup(cancel=true); recovering = false; event("suspend"); finishRebuffer(); destroyEngine()
    }
    fun resumePlayback() {
        mainThread(); if (!active || !suspended) return
        suspended = false
        if(terminal||waitingForSources)return
        event("resume"); createEngine(); loadCurrent()
    }
    private fun destroyEngine() {
        mediaLoads.clear()
        handler.removeCallbacks(ticker)
        val old = player; player = null; listener.onEngineChanged(null); old?.release()
    }
    fun trimIdle() { mainThread(); if (!active) destroyEngine() }
    fun stopPlayback() {
        listener.onActiveSource(null)
        navigation=PlaybackNavigation.empty;previewFactory=null;subtitleFiles=emptyMap()
        mainThread(); attempt++; mediaLoads.clear(); finishLookup(cancel=true);sourceLookup=null
        handler.removeCallbacksAndMessages(null); finishRebuffer()
        player?.stop(); player?.clearMediaItems()
        sources = emptyList()
        automaticSwitchPending=false
        firstFrame=false;firstFrameMs=null;attemptPrepared=false;attemptHadProgress=false;waitingForSources=false;discoveryPending=false;terminalError=null
        originals=emptyList();clearSessionTracks()
        val retired = client; client = null
        if (retired != null) transportCleanup.execute {
            try { retired.dispatcher.cancelAll(); retired.connectionPool.evictAll() }
            catch (error: Exception) { if (diagnosticsEnabled) android.util.Log.w("FilmPlayback", "Transport cleanup: " + error.javaClass.simpleName) }
            finally { retired.dispatcher.executorService.shutdown() }
        }
        suspended = false; terminal = false; recovering = false
    }
    fun snapshot(): JSONObject {
        mainThread(); val p = player
        return objectOf("firstFrame" to firstFrame, "positionMs" to retainedPosition(), "isPlaying" to (p?.isPlaying ?: false),
            "width" to (p?.videoSize?.width ?: 0), "height" to (p?.videoSize?.height ?: 0),
            "state" to p?.playbackState, "playWhenReady" to (p?.playWhenReady ?: wantedToPlay), "bufferedMs" to (p?.totalBufferedDuration ?: 0), "firstFrameMs" to firstFrameMs,
            "renderedBuffers" to (p?.videoDecoderCounters?.renderedOutputBufferCount ?: 0), "audioRenderedBuffers" to (p?.audioDecoderCounters?.renderedOutputBufferCount ?: 0),
            "audioMime" to p?.audioFormat?.sampleMimeType, "videoCodec" to videoCodec, "videoDecoder" to videoDecoder, "videoCapabilityProbe" to videoCapabilityProbe,
            "rebufferCount" to rebufferCount, "rebufferMs" to (rebufferMs + if (rebufferStarted != 0L) SystemClock.elapsedRealtime() - rebufferStarted else 0),
            "httpStatus" to httpCode, "headerVariant" to headerVariant, "error" to terminalError, "lastFailure" to lastFailure,
            "partNumber" to partNumber(), "partCount" to partCount(),
            "lastFailurePositionMs" to lastFailurePosition,
            "sourceIndex" to recovery.index, "sourceId" to sources.getOrNull(recovery.index)?.optString("id"),"sourceCount" to originals.size,
            "sourceSwitches" to switches, "sourceRestarts" to restarts, "enginesCreated" to enginesCreated,
            "sourceRefreshes" to refreshes,"waitingForSources" to waitingForSources,"terminal" to terminal,"bufferProfile" to sessionBuffer.name,"automaticQuality" to automaticQuality,"subtitlePolicy" to subtitlePolicy.name,
            "bufferTargetBytes" to bufferTargetBytes,
            "diagnosticsEnabled" to diagnosticsEnabled,
            "engineInstancesUsed" to engineInstancesUsed, "engineIdentity" to p?.let(System::identityHashCode), "suspended" to suspended, "resolving" to resolving,
            "droppedFrames" to droppedFrames, "audioUnderruns" to audioUnderruns, "downloadBytes" to transferBytes,
            "averageDownloadBps" to if (transferMs > 0) transferBytes * 8000 / transferMs else 0,
            "tracks" to JSONArray(lastTracks.toString()), "events" to JSONArray(events.toList()))
            .put("videoLimits",selector?.parameters?.let{v->objectOf("width" to v.maxVideoWidth,"height" to v.maxVideoHeight,"fps" to v.maxVideoFrameRate,
                "bitrate" to v.maxVideoBitrate,"viewportWidth" to v.viewportWidth,"viewportHeight" to v.viewportHeight)}?:JSONObject.NULL)
    }
    override fun close() {
        stopPlayback(); destroyEngine()
        synchronized(liveSessions){liveSessions.remove(this)}
    }
}
