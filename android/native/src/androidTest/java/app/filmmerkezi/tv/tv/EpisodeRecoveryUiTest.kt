package app.filmmerkezi.tv.tv

import android.os.SystemClock
import android.view.View
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.*
import app.filmmerkezi.tv.settings.AppSettings
import app.filmmerkezi.tv.settings.SourceScanProfile
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flowOf
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class EpisodeRecoveryUiTest {
    @Test fun failedCancelledAndSuccessfulTransitionsPreserveCurrentEpisodeAndDiscardReturnsToContent()=runBlocking {
        val f=Settings110Fixture();val installed=Sites.all;val base=RemoteAuditData().apply{includeRecords=false}
        val episodes=(1..3).map{n->val card=Card(ContentRef("filmcibaba","https://filmizle.ink/recovery-episode-$n/",ContentKind.EPISODE),
            "Yerel bölüm $n",workId="recovery:episode:$n",seriesIdentity=base.series.workId,episodeNumber=EpisodeNumber(1,n),seriesRef=base.series.ref)
            Episode(card,base.series.ref,card.episodeNumber!!)}
        var failNext=true;var holdNext=false;var failed=0;var holding=false
        val gate=CompletableDeferred<Unit>();val saved=mutableListOf<String>();val discarded=mutableListOf<String>();val begun=mutableListOf<String>()
        val media="http://10.0.2.2:8776/case/episode-recovery-${SystemClock.elapsedRealtime()}/master.m3u8"
        val data=object:TvData by base {
            override suspend fun detail(card:Card)=if(card.ref.kind==ContentKind.SERIES)Detail(card,episodes=episodes)else Detail(card)
            override suspend fun episodes(card:Card)=episodes
            override suspend fun episodeCatalog(card:Card)=SeriesEpisodes(episodes)
            override suspend fun records()=emptyList<LibraryRecord>()
            override suspend fun beginPlayback(card:Card):PlaybackCheckpoint {begun.add(card.title);return PlaybackCheckpoint(card.ref.id,card,0,0)}
            override suspend fun finishPlayback(cp:PlaybackCheckpoint,mode:PlaybackFinish,position:Long,duration:Long){(if(mode==PlaybackFinish.SAVE)saved else discarded).add(cp.card.title)}
            override fun episodeSourcePool(item:UnifiedItem,crossSite:Boolean,gate:suspend()->Unit)=flowOf(SourcePool(listOf(SourceOption("filmcibaba|${item.card.episodeNumber!!.number}|main",item.card.ref,"Yerel kaynak",media)),false))
            override suspend fun resolve(option:SourceOption):ResolvedSource {
                if(option.content.pageUrl.endsWith("-2/")){
                    if(failNext){failed++;throw DataFailure(FailureKind.HTTP,"fixture",httpCode=503)}
                    if(holdNext){holding=true;gate.await()}
                }
                return ResolvedSource(option.id,option.label,media,StreamType.HLS,referer="https://fixture.example.test/",userAgent="FM-EpisodeRecovery")
            }
        }
        try{
            Sites.installed(Sites.defaults.filter{it.id=="filmcibaba"})
            f.start(AppSettings(entry="RESTART",sourceScan=SourceScanProfile.SELECTED),customData=data)
            f.main{f.activity.findViewById<View>(R.id.tv_nav_series).performClick()};f.waitFor{f.tag(base.series.workId)!=null}
            f.main{f.tag(base.series.workId)!!.performClick()};f.waitFor{f.tag(episodes[0].card.ref.id)!=null}
            f.main{f.tag(episodes[0].card.ref.id)!!.performClick()};f.waitFor{f.activity.snapshotForUiTest().optBoolean("firstFrame")}
            f.main{f.activity.playbackSessionForTest().player!!.seekTo(25000)}
            f.waitFor{f.activity.snapshotForUiTest().optLong("positionMs")>=25000&&f.activity.findViewById<View>(R.id.fm_player_next).isEnabled}
            val before=f.snap();val engine=before.getInt("engineIdentity")
            f.main{f.activity.findViewById<View>(R.id.fm_player_next).performClick()}
            f.waitFor{failed>0&&f.activity.snapshotForUiTest().optBoolean("isPlaying")}
            assertEquals(episodes[0].card.title,f.snap().getString("playingTitle"));assertTrue(f.snap().getLong("positionMs")>=25000)
            failNext=false;holdNext=true
            var previousNotice=""
            f.main{previousNotice=f.activity.playerNoticeForTest()}
            f.main{f.activity.findViewById<View>(R.id.fm_player_next).performClick()};f.waitFor{holding}
            f.main{f.activity.findViewById<View>(R.id.fm_player_exit).performClick()};f.waitFor{f.activity.snapshotForUiTest().optBoolean("exit")}
            f.main{f.activity.classicOverlayForTest()!!.select("continue")};f.waitFor{f.activity.snapshotForUiTest().optBoolean("isPlaying")}
            gate.complete(Unit);holdNext=false;delay(200)
            f.main{assertEquals(previousNotice,f.activity.playerNoticeForTest())}
            assertEquals(episodes[0].card.title,f.snap().getString("playingTitle"));assertEquals(listOf(episodes[0].card.title),begun)
            f.main{f.activity.findViewById<View>(R.id.fm_player_next).performClick()}
            f.waitFor{f.activity.snapshotForUiTest().optString("playingTitle")==episodes[1].card.title&&f.activity.snapshotForUiTest().optBoolean("firstFrame")}
            val started=f.snap();assertEquals(engine,started.getInt("engineIdentity"));assertTrue(started.getLong("positionMs")<3000)
            assertEquals(listOf(episodes[0].card.title),saved)
            val at=SystemClock.elapsedRealtime();val position=started.getLong("positionMs")
            f.waitFor(30000){SystemClock.elapsedRealtime()-at>=16000&&f.activity.snapshotForUiTest().optLong("positionMs")>=position+15000&&f.activity.snapshotForUiTest().optInt("audioRenderedBuffers")>0}
            val after=f.snap();assertEquals(engine,after.getInt("engineIdentity"))
            f.main{f.activity.findViewById<View>(R.id.fm_player_exit).performClick()};f.waitFor{f.activity.snapshotForUiTest().optBoolean("exit")}
            f.main{f.activity.classicOverlayForTest()!!.select("discard")}
            f.waitFor{f.activity.snapshotForUiTest().isNull("playingTitle")&&f.activity.findViewById<View>(R.id.tv_season)?.isShown==true}
            assertEquals(listOf(episodes[1].card.title),discarded);assertEquals(listOf(episodes[0].card.title),saved)
            File(f.context.getExternalFilesDir(null),"episode-recovery.json").writeText(JSONObject().put("before",before).put("after",after)
                .put("advancedMs",after.getLong("positionMs")-position).put("wallMs",SystemClock.elapsedRealtime()-at)
                .put("failedNextPreserved",true).put("cancelledNextPreserved",true).put("sameEngine",true).put("savedPreviousOnly",true).put("discardedCurrentOnly",true).toString(2))
        }finally{gate.complete(Unit);f.close();Sites.installed(installed)}
    }
}
