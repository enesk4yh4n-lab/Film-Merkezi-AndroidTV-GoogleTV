package app.filmmerkezi.tv.tv

import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.widget.ImageView
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.Card
import app.filmmerkezi.tv.core.ContentIdentity
import app.filmmerkezi.tv.core.Sites
import com.bumptech.glide.*
import com.bumptech.glide.load.DecodeFormat
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.engine.bitmap_recycle.LruBitmapPool
import com.bumptech.glide.load.engine.cache.InternalCacheDiskCacheFactory
import com.bumptech.glide.load.engine.cache.LruResourceCache
import com.bumptech.glide.integration.okhttp3.OkHttpUrlLoader
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.LazyHeaders
import com.bumptech.glide.request.RequestOptions
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import java.io.InputStream
import java.util.concurrent.TimeUnit

internal object Posters {
    private var initialized=false
    private val memory=LruResourceCache(8L*1024*1024)
    private val pool=LruBitmapPool(2L*1024*1024)
    @Synchronized fun initialize(context:Context,services:TvServices) {
        if(initialized)return
        Glide.init(context.applicationContext,GlideBuilder()
            .setMemoryCache(memory)
            .setBitmapPool(pool)
            .setDiskCache(InternalCacheDiskCacheFactory(context.applicationContext,"tv-posters",24L*1024*1024))
            .setDefaultRequestOptions(RequestOptions().format(DecodeFormat.PREFER_RGB_565).disallowHardwareConfig().dontAnimate()))
        val dispatch=Dispatcher().apply{maxRequests=2;maxRequestsPerHost=2}
        val client=app.filmmerkezi.tv.NetworkPermissionGate.client(services.network.client,"image").newBuilder().dispatcher(dispatch).connectionPool(ConnectionPool(2,30,TimeUnit.SECONDS))
            .callTimeout(10,TimeUnit.SECONDS).build()
        val glide=Glide.get(context)
        glide.registry.replace(GlideUrl::class.java,InputStream::class.java,OkHttpUrlLoader.Factory(client))
        val avif=PosterAvifDecoder(glide.registry.imageHeaderParsers,glide.arrayPool,glide.bitmapPool)
        if(android.os.Build.VERSION.SDK_INT<31)
            glide.registry.prepend(InputStream::class.java,android.graphics.Bitmap::class.java,avif)
        else glide.registry.append(InputStream::class.java,android.graphics.Bitmap::class.java,avif)
        initialized=true
    }
    fun load(view:ImageView,card:Card?,width:Int,height:Int,alternatives:List<Card> = emptyList()) {
        if(!app.filmmerkezi.tv.settings.SettingsRepository.get(view.context).value.showPosters){clear(view);return}
        fun model(candidate:Card?)=candidate?.poster?.takeIf{it.startsWith("https://")}?.let{
            val site=Sites.get(candidate.ref.siteId)
            val headers=LazyHeaders.Builder().addHeader("Referer",site.base+"/")
            Sites.imageHeaders(site.id).forEach{(name,value)->headers.setHeader(name,value)}
            GlideUrl(app.filmmerkezi.tv.core.SiteAddresses.rebase(it,site),headers.build())
        }
        val primary=model(card)
        val alternate=card?.let{current->alternatives.firstOrNull{it.ref.id!=current.ref.id&&it.ref.kind==current.ref.kind&&
            it.poster.startsWith("https://")&&it.poster!=current.poster&&ContentIdentity.equivalent(current,it)}?.let(::model)}
        // Empty art is a local view state, not an image request. In particular do not
        // allocate a Glide target/request on every attach of a logo-only card.
        if(primary==null&&alternate==null){clear(view,width,height);return}
        val logo=placeholder(view,width,height)
        val manager=Glide.with(view)
        fun request(url:GlideUrl?)=manager.asBitmap().load(url).override(width,height).centerCrop()
            .format(DecodeFormat.PREFER_RGB_565).disallowHardwareConfig()
            .diskCacheStrategy(DiskCacheStrategy.RESOURCE).dontAnimate()
            .placeholder(logo).error(logo).fallback(logo)
        val load=request(primary?:alternate)
        if(primary!=null&&alternate!=null)load.error(request(alternate))
        load.into(view)
    }
    private class Logo(val artWidth:Int,val artHeight:Int,logo:android.graphics.drawable.Drawable):LayerDrawable(arrayOf(ColorDrawable(0xFF1D2B3D.toInt()),logo)){
        override fun getIntrinsicWidth()=-1
        override fun getIntrinsicHeight()=-1
    }
    private fun placeholder(view:ImageView,width:Int,height:Int):LayerDrawable {
        (view.drawable as? Logo)?.takeIf{it.artWidth==width&&it.artHeight==height}?.let{return it}
        val logo=checkNotNull(view.context.getDrawable(R.drawable.classic_logo))
        val size=(minOf(width,height)*0.40f).toInt().coerceAtLeast(1)
        return Logo(width,height,logo).apply{
            setLayerSize(1,size,size)
            setLayerGravity(1,Gravity.CENTER)
        }
    }
    // RecyclerView may unbind after Activity.onDestroy; use the application manager.
    // Glide.clear locates the request's owning manager even when it is another one.
    fun clear(view:ImageView)=clear(view,view.width.takeIf{it>0}?:view.dp(123),view.height.takeIf{it>0}?:view.dp(152))
    private fun clear(view:ImageView,width:Int,height:Int){
        // Glide stores its target in its reserved keyed tag. Avoid creating a
        // RequestManager just to clear a view which has never requested media.
        if(view.getTag(com.bumptech.glide.R.id.glide_custom_view_target_tag)!=null)
            Glide.with(view.context.applicationContext).clear(view)
        val logo=placeholder(view,width,height)
        if(view.drawable!==logo)view.setImageDrawable(logo)
    }
    fun trim(context:Context,level:Int){if(initialized){
        if(level==android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW||
            level==android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL||
            level>=android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)Glide.get(context).clearMemory()
        else Glide.get(context).trimMemory(level)
    }}
    internal fun memoryForTest()=longArrayOf(memory.currentSize,pool.currentSize)
    suspend fun diskBytes(context:Context):Long=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){
        java.io.File(context.cacheDir,"tv-posters").walkTopDown().filter{it.isFile}.sumOf{it.length()}
    }
    suspend fun clearCache(context:Context){
        if(initialized){
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main){Glide.get(context).clearMemory()}
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){Glide.get(context).clearDiskCache()}
        }
    }
}
