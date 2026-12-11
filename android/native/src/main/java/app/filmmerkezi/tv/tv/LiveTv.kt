package app.filmmerkezi.tv.tv

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import app.filmmerkezi.tv.NetworkPermissionGate
import app.filmmerkezi.tv.updates.CommonNetworkPolicy
import app.filmmerkezi.tv.updates.CommonPolicyRuntime
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.updates.DistributionManager
import app.filmmerkezi.tv.updates.LiveChannels
import kotlinx.coroutines.*

internal fun showLiveTv(body:LinearLayout,focusEntry:(View)->Unit,openUpdates:()->Unit){
    val c=body.context
    fun u(x:Int)=ClassicUi.u(c,x.toFloat())
    val root=LinearLayout(c).apply{orientation=LinearLayout.VERTICAL}
    body.addView(root,LinearLayout.LayoutParams(-1,0,1f))
    root.addView(ClassicUi.text(c,c.getString(R.string.live_tv),22f,bold=true),LinearLayout.LayoutParams(-1,u(38)))
    val status=ClassicUi.text(c,c.getString(R.string.live_loading))
    root.addView(status)
    val job=CoroutineScope(Dispatchers.Main.immediate+SupervisorJob())
    root.addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener{
        override fun onViewAttachedToWindow(v:View)=Unit
        override fun onViewDetachedFromWindow(v:View){job.cancel()}
    })
    job.launch{
        val manager=DistributionManager.get(c)
        val channels=withContext(Dispatchers.IO){LiveChannels.installed(manager)}
        if(channels.isEmpty()){
            status.setText(R.string.live_empty)
            val catalog=ClassicUi.button(c,c.getString(R.string.hub_catalog)){openUpdates()}
            root.addView(catalog,LinearLayout.LayoutParams(u(220),u(38)))
            focusEntry(catalog)
            return@launch
        }
        val preferences=c.getSharedPreferences("live_tv",0)
        val favourites=preferences.getStringSet("favourites",emptySet()).orEmpty().toMutableSet()
        val groups=channels.groupBy{it.group}
        val filters=listOf(null,"*")+groups.keys.filter{it!="*"}.sorted()
        val row=LinearLayout(c)
        fun liveList()=ListView(c).apply{
            id=View.generateViewId();isFocusable=true
            selector=ClassicUi.shape(c,android.graphics.Color.TRANSPARENT,4f,ClassicUi.gold,1.4f)
            setDrawSelectorOnTop(true)
        }
        val groupList=liveList()
        val channelList=liveList()
        groupList.nextFocusRightId=channelList.id
        channelList.nextFocusLeftId=groupList.id
        row.addView(groupList,LinearLayout.LayoutParams(u(225),-1))
        row.addView(channelList,LinearLayout.LayoutParams(0,-1,1f))
        root.addView(row,LinearLayout.LayoutParams(-1,0,1f))
        focusEntry(groupList)
        fun adapter(labels:List<String>)=object:BaseAdapter(){
            override fun getCount()=labels.size
            override fun getItem(position:Int)=labels[position]
            override fun getItemId(position:Int)=position.toLong()
            override fun getView(position:Int,recycled:View?,parent:ViewGroup):View{
                val view=(recycled as? TextView)?:ClassicUi.text(c,"",13f).apply{
                    gravity=android.view.Gravity.CENTER_VERTICAL;setPadding(u(12),0,u(12),0)
                    layoutParams=AbsListView.LayoutParams(-1,u(35))
                }
                view.text=getItem(position)
                return view
            }
        }
        fun filterLabel(filter:String?)=when(filter){
            null->c.getString(R.string.live_all)
            "*"->c.getString(R.string.live_favourites)
            ""->c.getString(R.string.live_other)
            else->filter
        }
        var filter:String?=null
        var displayed=channels
        fun render(selection:Int=0){
            displayed=when(filter){null->channels;"*"->channels.filter{it.id in favourites};else->groups[filter].orEmpty()}
            channelList.adapter=adapter(displayed.map{(if(it.id in favourites)"★  " else "")+it.name+
                if(it.web)c.getString(R.string.live_web_suffix) else ""})
            if(displayed.isNotEmpty())channelList.setSelection(selection.coerceIn(displayed.indices))
            status.text=c.getString(R.string.live_count,filterLabel(filter),displayed.size)
        }
        groupList.adapter=adapter(filters.map(::filterLabel))
        groupList.setOnItemClickListener{_,_,position,_->filter=filters[position];render();if(displayed.isNotEmpty())channelList.requestFocus()}
        channelList.setOnItemLongClickListener{_,_,position,_->
            val id=displayed[position].id
            if(!favourites.remove(id))favourites.add(id)
            preferences.edit().putStringSet("favourites",favourites.toSet()).apply()
            render(position);true
        }
        channelList.setOnItemClickListener{_,_,position,_->
            val channel=displayed[position]
            if(channel.web){
                try{c.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(channel.url)))}
                catch(_:ActivityNotFoundException){Toast.makeText(c,R.string.live_no_browser,Toast.LENGTH_SHORT).show()}
            }else c.startActivity(Intent(c,LivePlaybackActivity::class.java).putExtra("channel",channel.name)
                .putExtra("media",channel.url).putExtra("repository",channel.repository))
        }
        render()
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class LivePlaybackActivity:Activity(){
    private var player:ExoPlayer?=null
    private lateinit var video:PlayerView
    private lateinit var status:TextView
    private lateinit var retry:View
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        video=PlayerView(this).apply{useController=false;keepScreenOn=true}
        val frame=FrameLayout(this).apply{setBackgroundColor(android.graphics.Color.BLACK);addView(video,FrameLayout.LayoutParams(-1,-1))}
        val controls=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(20,16,20,16);setBackgroundColor(ClassicUi.background)}
        val back=ClassicUi.button(this,getString(R.string.live_back)){finish()}
        controls.addView(back)
        status=ClassicUi.text(this,"")
        controls.addView(status)
        retry=ClassicUi.button(this,getString(R.string.live_retry)){startStream()}
        controls.addView(retry)
        frame.addView(controls,FrameLayout.LayoutParams(-2,-2,android.view.Gravity.TOP or android.view.Gravity.START))
        setContentView(frame)
        back.requestFocus()
    }
    override fun onStart(){super.onStart();startStream()}
    private fun startStream(){
        stopStream()
        retry.visibility=View.GONE
        val addr=LiveChannels.address(intent.getStringExtra("media").orEmpty())
        val policy=runCatching {
            CommonPolicyRuntime.iptvPolicy(DistributionManager.get(this).store.snapshot(),intent.getStringExtra("repository").orEmpty())
        }.getOrNull()
        if(addr==null||policy==null||!policy.allows(addr.toString(),CommonNetworkPolicy.Use.MEDIA)){
            status.setText(R.string.live_not_allowed);return
        }
        status.setText(R.string.live_loading)
        val client=NetworkPermissionGate.client(okhttp3.OkHttpClient.Builder().followSslRedirects(false).build(),"media"){
            policy.allows(it,CommonNetworkPolicy.Use.MEDIA)
        }
        val factory=DefaultMediaSourceFactory(OkHttpDataSource.Factory(client))
        val engine=ExoPlayer.Builder(this).setMediaSourceFactory(factory).build()
        player=engine;video.player=engine
        engine.addListener(object:Player.Listener{
            override fun onPlaybackStateChanged(state:Int){if(state==Player.STATE_READY)status.text=intent.getStringExtra("channel")}
            override fun onPlayerError(error:PlaybackException){status.setText(R.string.live_failed);retry.visibility=View.VISIBLE;retry.requestFocus()}
        })
        val item=MediaItem.Builder().setUri(addr.toString())
        if(addr.encodedPath.endsWith(".m3u8",true))item.setMimeType(MimeTypes.APPLICATION_M3U8)
        if(addr.encodedPath.endsWith(".mpd",true))item.setMimeType(MimeTypes.APPLICATION_MPD)
        engine.setMediaItem(item.build());engine.prepare();engine.play()
    }
    private fun stopStream(){video.player=null;player?.release();player=null}
    override fun onStop(){stopStream();super.onStop()}
}
