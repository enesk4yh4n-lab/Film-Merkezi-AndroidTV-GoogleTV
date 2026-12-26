package app.filmmerkezi.tv.updates

import android.content.Intent
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.NativeMainActivity
import app.filmmerkezi.tv.NetworkPermissionGate
import app.filmmerkezi.tv.core.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

@androidx.media3.common.util.UnstableApi
class Dizi89PlaybackTest {
    @Test fun uxPlayerMasterIsResolvedAndExoPlaysForFifteenSeconds()=runBlocking {
        val ins=InstrumentationRegistry.getInstrumentation();val context=ins.targetContext
        assertTrue(context.packageName.endsWith(".qa"))
        val before=NetworkPermissionGate.checker;val sites=Sites.all
        NetworkPermissionGate.checker={url,_->val host=android.net.Uri.parse(url).host.orEmpty();host=="dcdlc9f2bddfff97.xyz"||host.endsWith(".makesomthingup.click")||host.endsWith(".centralodsseyproud.click")||Regex("(?:delta|epsilon|gamma)\\.[a-z0-9-]+\\.click").matches(host)}
        Sites.installed(listOf(SiteSpec("dizi89","P023","https://dizi89.life","/ara?q=","/filmler","a","h2")))
        val player="https://dcdlc9f2bddfff97.xyz/player/wzx5XyPILUnFSPfVXevYousY"
        val option=SourceOption("p023-live",ContentRef("dizi89","https://dizi89.life/dizi/game-of-thrones/sezon/1/bolum/1",ContentKind.EPISODE),"P023",player,extractor="uxplayer-hls",fields=mapOf("playerUrl" to player))
        var activity:NativeMainActivity?=null
        try {
            val resolved=AddonSourceResolver(ProviderNetwork(context)).resolve(option)
            assertTrue(resolved.url.contains(".makesomthingup.click/"))
            activity=ins.startActivitySync(Intent(context,NativeMainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as NativeMainActivity
            val target=activity!!
            val client=NetworkPermissionGate.client(OkHttpClient(),"playback")
            ins.runOnMainSync { val method=target.javaClass.declaredMethods.single{it.name.startsWith("startSourcesWithClientForTest")};method.isAccessible=true;method.invoke(target,listOf(Contracts.source(resolved)),client) }
            val deadline=SystemClock.elapsedRealtime()+60000;var state=JSONObject()
            while(SystemClock.elapsedRealtime()<deadline){delay(500);ins.runOnMainSync{state=target.playbackSnapshotForTest()};if(state.optBoolean("firstFrame")&&state.optLong("positionMs")>=15000||!state.isNull("error"))break}
            File(context.getExternalFilesDir(null),"p023-repair-playback.json").writeText(state.toString(2))
            assertTrue(state.toString(),state.optBoolean("firstFrame"));assertTrue(state.toString(),state.optLong("positionMs")>=15000)
        } finally { activity?.let{a->ins.runOnMainSync{a.finish()}};NetworkPermissionGate.checker=before;Sites.installed(sites) }
    }
}
