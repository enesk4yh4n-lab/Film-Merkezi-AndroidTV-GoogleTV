package app.filmmerkezi.tv.tv

import android.view.View
import android.graphics.drawable.BitmapDrawable
import android.widget.ImageView
import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import app.filmmerkezi.tv.updates.PhoneIptvPairing
import app.filmmerkezi.tv.updates.UserIptv
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean

class PhoneIptvPairingUiTest {
    @Test fun offerWaitsForTvApprovalAndImportsExactlyOnce()=exercise(cancel=false)
    @Test fun cancellingTheOfferKeepsTheLibraryUnchanged()=exercise(cancel=true)
    private fun exercise(cancel:Boolean):Unit=runBlocking {
        val f=Settings110Fixture()
        val disk=File(f.context.cacheDir,"phone-ui-${UUID.randomUUID()}.json")
        val store=UserIptv(f.context,disk)
        val payloads=AtomicInteger();val completed=AtomicInteger()
        val offered=AtomicBoolean(false)
        val playlist="#EXTM3U\n#EXTINF:-1,Phone QA\nhttps://media.example.org/live.m3u8\n"
        val http=OkHttpClient.Builder().addInterceptor { chain ->
            check(chain.request().url.host=="pair.example")
            val body=when(chain.request().url.encodedPath.substringAfterLast('/')) {
                "sessions"->JSONObject().put("protocol",1).put("code","123456").put("token","a".repeat(64)).put("expiresIn",300).toString()
                "status"->if(offered.get())JSONObject().put("state","offered").put("offer",JSONObject().put("kind","file").put("name","Phone QA list").put("size",playlist.toByteArray().size)).toString()
                    else """{"state":"waiting"}"""
                "payload"->{payloads.incrementAndGet();playlist}
                "complete"->{completed.incrementAndGet();"{}"}
                else->"{}"
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("Local relay").body(body.toResponseBody()).build()
        }.build()
        var dialog:ClassicDialog?=null
        try {
            store.load();f.start(customData=UpdateTestData.empty())
            f.main { dialog=PhoneIptvPairingDialog(f.activity,f.activity.scope,store,
                {PhoneIptvPairing(http,"https://pair.example")}).open{} }
            f.waitFor{dialog?.window?.decorView?.findViewWithTag<View>("phone:code")!=null}
            f.waitFor{dialog?.window?.decorView?.findViewWithTag<View>("phone:remaining")?.height?.let{it>0}==true}
            f.main {
                for(tag in listOf("phone:code","phone:address","phone:remaining")) {
                    val view=dialog!!.window!!.decorView.findViewWithTag<View>(tag)
                    val rect=android.graphics.Rect()
                    assertTrue("$tag must be visible without scrolling",view.getGlobalVisibleRect(rect))
                    assertEquals("$tag must not be clipped",view.height,rect.height())
                }
                val image=dialog!!.window!!.decorView.findViewWithTag<ImageView>("phone:qr")
                val bitmap=(image.drawable as BitmapDrawable).bitmap
                val pixels=IntArray(bitmap.width*bitmap.height)
                bitmap.getPixels(pixels,0,bitmap.width,0,0,bitmap.width,bitmap.height)
                val decoded=MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(bitmap.width,bitmap.height,pixels))))
                assertEquals("https://pair.example/#123456",decoded.text)
            }
            if(!cancel)f.screenshot("phone-pairing-waiting.png")
            offered.set(true)
            f.waitFor{dialog?.window?.decorView?.findViewWithTag<View>("phone:accept")!=null}
            delay(250)
            assertEquals(0,payloads.get());assertTrue(store.state.value.lists.isEmpty())
            if(cancel) {
                f.main{dialog!!.cancel()};delay(200)
                assertEquals(0,payloads.get());assertEquals(0,completed.get())
                assertTrue(store.state.value.lists.isEmpty())
                return@runBlocking
            }
            f.screenshot("phone-pairing-offer.png")
            f.main { dialog!!.window!!.decorView.findViewWithTag<View>("phone:accept").apply{assertTrue(hasFocus());performClick()} }
            f.waitFor{dialog?.window?.decorView?.findViewWithTag<View>("phone:done")!=null}
            assertEquals(1,payloads.get());assertEquals(1,completed.get())
            assertEquals("Phone QA list",store.state.value.lists.single().name)
            val reopened=UserIptv(f.context,disk).also{it.load()}
            assertTrue(reopened.state.value.lists.single().playlist.contains("Phone QA"))
            f.main{dialog!!.dismiss()}
        } finally {
            f.main{dialog?.dismiss()};f.close();disk.delete();File(disk.path+".bak").delete()
            http.dispatcher.executorService.shutdown()
        }
    }
}
