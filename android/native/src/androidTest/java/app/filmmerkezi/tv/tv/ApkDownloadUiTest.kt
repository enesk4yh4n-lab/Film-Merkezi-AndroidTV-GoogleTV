package app.filmmerkezi.tv.tv

import android.content.pm.PackageManager
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.updates.*
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.buffer
import okio.source
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ApkDownloadUiTest {
    @Suppress("DEPRECATION")
    @Test fun resumesInterruptedApkAndKeepsInstallAfterReopen()=runBlocking {
        val ins=InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("apkResumeFixture")=="yes")
        val context=ins.targetContext
        check(context.packageName.endsWith(".qa"))
        val binary=File(context.getExternalFilesDir(null),"update-center-next-qa.apk").readBytes()
        val installed=context.packageManager.getPackageInfo(context.packageName,PackageManager.GET_SIGNATURES)
        val code=installed.versionCode+1
        val certificate=UpdateProtocol.sha(installed.signatures!!.first().toByteArray())
        val sha=UpdateProtocol.sha(binary)
        val url="https://github.com/enesk4yh4n-lab/Film-Merkezi-AndroidTV-GoogleTV/releases/download/test/fixture.apk"
        val feed=JSONObject().put("schemaVersion",1).put("packageName","app.filmmerkezi.tv")
            .put("versionName","QA").put("versionCode",code).put("minSdk",23).put("url",url).put("size",binary.size)
            .put("sha256",sha).put("certificateSha256",certificate).put("notes","Yerel QA").toString().toByteArray()
        val signer=KeyPairGenerator.getInstance("RSA").apply{initialize(2048)}.generateKeyPair()
        val key=Base64.getEncoder().encodeToString(signer.public.encoded)
        val signature=Base64.getEncoder().encodeToString(Signature.getInstance("SHA256withRSA").run{
            initSign(signer.private);update(feed);sign()
        })
        val ranges=CopyOnWriteArrayList<String>()
        val firstChunk=CountDownLatch(1)
        val interrupt=CountDownLatch(1)
        val client=OkHttpClient.Builder().addInterceptor{chain->
            val request=chain.request()
            val response=Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("QA fixture")
            when(request.url.toString()){
                DistributionManager.APP_ROOT+"update.json"->response.body(feed.toResponseBody()).build()
                DistributionManager.APP_ROOT+"update.sig"->response.body(signature.toResponseBody()).build()
                url->{
                    val range=request.header("Range").orEmpty()
                    ranges.add(range)
                    if(range.isEmpty()){
                        val body=object:ResponseBody(){
                            override fun contentType()=null
                            override fun contentLength()=binary.size.toLong()
                            private val prefix=binary.copyOf(8192).inputStream().source()
                            private var sent=false
                            private val data=object:okio.Source{
                                override fun read(sink:Buffer,byteCount:Long):Long {
                                    if(!sent){sent=true;return prefix.read(sink,byteCount)}
                                    firstChunk.countDown()
                                    check(interrupt.await(15,TimeUnit.SECONDS))
                                    throw IOException("QA network interruption")
                                }
                                override fun timeout()=prefix.timeout()
                                override fun close()=prefix.close()
                            }.buffer()
                            override fun source()=data
                        }
                        response.body(body).build()
                    }else{
                        val start=range.removePrefix("bytes=").removeSuffix("-").toInt()
                        response.code(206).header("Content-Range","bytes $start-${binary.lastIndex}/${binary.size}")
                            .body(binary.copyOfRange(start,binary.size).toResponseBody()).build()
                    }
                }
                else->error("Unexpected QA origin")
            }
        }.build()
        fun manager()=DistributionManager(context,UpdateTransport(context,client),key)
        var m=manager()
        val original=m.store.snapshot()
        val singleton=DistributionManager::class.java.getDeclaredField("singleton").apply{isAccessible=true}
        val old=singleton.get(null)
        var fixture:Settings110Fixture?=null
        val ready=File(m.store.directory,"application-$code.apk")
        val partial=File(m.store.directory,"application-$code-$sha.partial.apk")
        fun action(f:Settings110Fixture)=f.tag("updates:application") as? TextView
        suspend fun open():Settings110Fixture {
            singleton.set(null,m)
            return Settings110Fixture().also{f->
                fixture=f
                f.start(customData=UpdateTestData.empty())
                f.main{f.activity.settingsForTest();f.tag("settings-category:updates").requestFocus()}
            }
        }
        try{
            assertFalse(ready.exists());assertFalse(partial.exists())
            m.store.commit{it.put("repositories",JSONObject()).remove("appHighestCode");it.remove("appFeed");it.remove("appFeedHash");it.remove("appFeedSignature")}
            m.check()
            var f=open()
            f.waitFor{action(f)?.text==f.activity.getString(R.string.updates_download)}
            f.main{action(f)!!.performClick()}
            assertTrue(firstChunk.await(15,TimeUnit.SECONDS))
            f.waitFor{m.apkDownload.value.bytes==8192L}
            assertNull(m.readyApk())
            interrupt.countDown()
            f.waitFor{m.apkDownload.value.phase==ApkDownloadPhase.FAILED}
            assertEquals(8192L,partial.length())
            f.close();fixture=null

            m=manager();f=open()
            f.waitFor{action(f)?.text==f.activity.getString(R.string.apk_download_resume)}
            assertEquals(8192L,m.apkDownload.value.bytes)
            f.main{action(f)!!.performClick()}
            f.waitFor{action(f)?.text==f.activity.getString(R.string.updates_install)}
            assertEquals(listOf("","bytes=8192-"),ranges.toList())
            assertEquals(binary.size.toLong(),m.readyApk()?.length())
            f.close();fixture=null

            m=manager();f=open()
            f.waitFor{action(f)?.text==f.activity.getString(R.string.updates_install)}
            assertEquals(ready,m.readyApk())
            assertEquals(2,ranges.size)
            f.screenshot("unified-update-apk-ready.png")
        }finally{
            interrupt.countDown();m.cancelApkDownload();fixture?.close()
            singleton.set(null,old)
            m.store.commit{state->state.keys().asSequence().toList().forEach(state::remove);original.keys().forEach{state.put(it,original.get(it))}}
            ready.delete();partial.delete()
            client.dispatcher.executorService.shutdown()
        }
    }
}
