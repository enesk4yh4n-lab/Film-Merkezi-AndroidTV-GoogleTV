package app.filmmerkezi.tv.updates

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.webkit.*
import app.filmmerkezi.tv.NetworkPermissionGate
import app.filmmerkezi.tv.core.*
import app.filmmerkezi.tv.tv.RecipeBrowserNetwork
import java.io.ByteArrayInputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject

/** Detached, per-call browser in the plugin process. It never becomes the video player. */
internal class PluginBrowserService(private val context:Context,
    private val networkFactory:((PluginBrowserRequest,MutableList<Cookie>)->RecipeBrowserNetwork)?=null) {
    companion object {
        private val slot=Mutex()
        private var dataDirectoryPrepared=false
    }

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun call(method:String,payload:String,cookies:MutableList<Cookie>):String=slot.withLock {
        val request=PluginBrowserRequest.parse(method,JSONObject(payload))
        val qa=app.filmmerkezi.tv.BuildConfig.APPLICATION_ID.endsWith(".qa")
        fun observe(message:String){if(qa)android.util.Log.d("FilmBrowserQa",message)}
        NetworkPermissionGate.requireAllowed(request.url.toString(),"player")
        withContext(Dispatchers.Main) {
            // Android 9+ forbids the main and plugin processes sharing one WebView directory.
            if(!dataDirectoryPrepared) {
                if(Build.VERSION.SDK_INT>=28)WebView.setDataDirectorySuffix("film-plugins")
                dataDirectoryPrepared=true
            }
            val result=CompletableDeferred<JSONObject>()
            val network=networkFactory?.invoke(request,cookies)?:RecipeBrowserNetwork({uri->
                uri.scheme=="https"&&uri.encodedUserInfo==null&&(uri.port==-1||uri.port==443)&&
                    listOf("player","script","api","media","image").any{NetworkPermissionGate.allows(uri.toString(),it)}
            },trace={host,verb,status->observe("network $verb $status host=$host")},
                postEndpoint=request.postEndpoint?.let{Uri.parse(it.toString())},playerPage=Uri.parse(request.url.toString()),
                earlyScript=request.script.takeIf{request.sameOriginPostSuffix!=null},initialCookies=synchronized(cookies){cookies.toList()},
                baseClient=app.filmmerkezi.tv.LegacyTls.configure(context.applicationContext,okhttp3.OkHttpClient.Builder()).build())
            val initialDocument=request.initialDocument()
            var view:WebView?=null
            var rendererGone=false
            var loaded=false
            val bootstrapPending=java.util.concurrent.atomic.AtomicBoolean(initialDocument!=null)
            var evaluating=false
            var polling:Runnable?=null
            val handler=Handler(Looper.getMainLooper())
            try {
                val browser=try { WebView(context) } catch(e:Exception) {
                    throw DataFailure(FailureKind.UNSUPPORTED,"Tarayıcı hazırlığı için Android WebView kullanılamıyor","browser",cause=e)
                }
                view=browser
                browser.settings.apply {
                    javaScriptEnabled=true;domStorageEnabled=true
                    allowFileAccess=false;allowContentAccess=false
                    javaScriptCanOpenWindowsAutomatically=false;setSupportMultipleWindows(false)
                    mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW
                }
                browser.layout(0,0,1280,720)
                browser.webViewClient=object:WebViewClient() {
                    override fun shouldOverrideUrlLoading(view:WebView,request:WebResourceRequest)=true
                    override fun onPageFinished(view:WebView,url:String) {
                        observe("finished expected=${url==request.url.toString()} scheme=${Uri.parse(url).scheme}")
                        if(url==request.url.toString()||initialDocument?.let{matchesPluginBootstrapDocument(url,it,allowEmptyPlaceholder=!bootstrapPending.get())}==true)loaded=true
                    }
                    override fun onRenderProcessGone(view:WebView,detail:RenderProcessGoneDetail):Boolean {
                        rendererGone=true
                        result.completeExceptionally(DataFailure(FailureKind.NETWORK,"Tarayıcı hazırlık süreci kapandı","browser"))
                        return true
                    }
                    override fun onReceivedError(view:WebView,request:WebResourceRequest,error:WebResourceError) {
                        if(request.isForMainFrame)result.completeExceptionally(DataFailure(FailureKind.NETWORK,"Hazırlık sayfası yüklenemedi","browser"))
                    }
                    override fun onReceivedHttpError(view:WebView,request:WebResourceRequest,error:WebResourceResponse) {
                        observe("http-error main=${request.isForMainFrame} status=${error.statusCode} scheme=${request.url.scheme} host=${request.url.host}")
                        if(request.isForMainFrame)result.completeExceptionally(DataFailure(FailureKind.HTTP,"Hazırlık sayfası HTTP ${error.statusCode}","browser",error.statusCode))
                    }
                    override fun shouldInterceptRequest(view:WebView,webRequest:WebResourceRequest):WebResourceResponse? {
                        observe("request main=${webRequest.isForMainFrame} expected=${webRequest.url.toString()==request.url.toString()} scheme=${webRequest.url.scheme} host=${webRequest.url.host}")
                        if(webRequest.isForMainFrame&&initialDocument?.let{matchesPluginBootstrapDocument(webRequest.url.toString(),it,allowEmptyPlaceholder=true)}==true&&bootstrapPending.compareAndSet(true,false))return null
                        if(webRequest.isForMainFrame&&webRequest.url.toString()!=request.url.toString())
                            return WebResourceResponse("text/plain","UTF-8",403,"Blocked",emptyMap(),ByteArrayInputStream(byteArrayOf()))
                        return network.load(webRequest,{uri->method=="prepare"&&uri.toString().toHttpUrlOrNull()?.let(request::matches)==true}) { media->
                            val referer=request.url.toString()
                            val source=ResolvedSource("browser","Tarayıcı kaynağı",media.toString(),StreamType.HLS,
                                referer=referer,headers=mapOf("Referer" to referer,"Origin" to "https://${request.url.host}"),
                                sessionCookies=network.sessionCookies(media))
                            result.complete(Contracts.source(source))
                        }
                    }
                }
                val poll=object:Runnable {
                    override fun run() {
                        if(result.isCompleted)return
                        if(loaded&&!evaluating) {
                            evaluating=true
                            browser.evaluateJavascript(request.script) { value->
                                observe("evaluated empty=${value==null||value=="null"||value=="undefined"}")
                                evaluating=false
                                if(method=="evaluate"&&value!=null&&value!="null"&&value!="undefined"&&!result.isCompleted) {
                                    runCatching { JSONArray("[$value]").get(0) }.onSuccess {
                                        result.complete(JSONObject().put("result",it).put("url",request.url.toString()))
                                    }.onFailure { result.completeExceptionally(DataFailure(FailureKind.PARSE,"Tarayıcı betik sonucu geçersiz","browser",cause=it)) }
                                }
                            }
                        }
                        handler.postDelayed(this,request.pollMs)
                    }
                }
                polling=poll
                browser.onResume()
                if(initialDocument==null)browser.loadUrl(request.url.toString())
                else browser.loadDataWithBaseURL(request.url.toString(),initialDocument,"text/html","UTF-8",null)
                handler.post(poll)
                val answer=withTimeoutOrNull(request.timeoutMs){result.await()}
                    ?:throw DataFailure(FailureKind.TIMEOUT,"Tarayıcı hazırlığı zaman aşımına uğradı","browser")
                if(method=="prepare")answer.put("userAgent",browser.settings.userAgentString)
                answer.toString()
            } finally {
                result.cancel()
                val browser=view
                if(browser!=null) {
                    polling?.let(handler::removeCallbacks)
                    if(!rendererGone){browser.stopLoading();browser.onPause();browser.webViewClient=WebViewClient()}
                    browser.removeAllViews();browser.destroy()
                }
                synchronized(cookies) {
                    for(cookie in network.allCookies()) {
                        cookies.removeAll{it.name==cookie.name&&it.domain==cookie.domain&&it.path==cookie.path}
                        if(cookie.expiresAt>System.currentTimeMillis()&&cookies.size<128)cookies.add(cookie)
                    }
                }
                withContext(NonCancellable+Dispatchers.IO){network.close()}
            }
        }
    }
}
