package app.filmmerkezi.tv.updates

import android.content.ContextWrapper
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Runs through the actual installed client, including the 1.0.0 parser. */
object UpdateFeedCompatibilityProbe {
    fun run(arguments: Bundle, result: Bundle) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val candidate = arguments.getString("candidate") == "true"
        val sandbox = if (candidate) File(context.cacheDir, "feed-probe-${UUID.randomUUID()}").apply { mkdirs() } else null
        val target = if (sandbox == null) context else object : ContextWrapper(context) {
            override fun getFilesDir(): File = sandbox
        }
        val input = File(context.getExternalFilesDir(null), "feed-compat-inputs")
        val manager = if (!candidate) DistributionManager.get(context) else {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val name = chain.request().url.encodedPath.substringAfterLast('/')
                check(name in setOf("update.json", "update.sig"))
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("Local candidate").body(File(input, name).readBytes().toResponseBody()).build()
            }.build()
            DistributionManager(target, UpdateTransport(target, client))
        }
        manager.checkApplication()
        val state = manager.status.value
        result.putString("clientVersion", context.packageManager.getPackageInfo(context.packageName, 0).versionName)
        result.putString("checkState", state.appCheck.name)
        result.putString("appError", state.appError)
        if (arguments.getString("expectFailure") == "true") {
            check(state.appCheck == CheckState.FAILED && state.appError.contains("metni")) { state.appError }
        } else {
            val expected = arguments.getString("expectedCode", "59")!!.toInt()
            check(state.appCheck == CheckState.AVAILABLE && state.release?.code == expected) { state.appError }
            result.putString("offeredVersion", state.release!!.name)
            if (arguments.getString("download") == "true") {
                manager.downloadApk()
                check(manager.status.value.apk?.length() == state.release!!.size.toLong()) { manager.status.value.message }
                result.putBoolean("downloadVerified", true)
            }
        }
        File(context.getExternalFilesDir(null), "feed-compat-result.json").writeText(JSONObject()
            .put("clientVersion", result.getString("clientVersion"))
            .put("state", state.appCheck.name).put("offeredVersion", state.release?.name)
            .put("candidate", candidate).put("downloadVerified", result.getBoolean("downloadVerified")).toString(2))
    }
}
