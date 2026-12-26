package app.filmmerkezi.tv.updates
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class P024LocalInstallTest {
 @Test fun installSignedP024InQaOnly()=runBlocking {
  val context=InstrumentationRegistry.getInstrumentation().targetContext
  assertEquals("app.filmmerkezi.tv.qa",context.packageName)
  val folder=File(context.getExternalFilesDir(null),"p024-local-qa").canonicalFile
  val client=OkHttpClient.Builder().addInterceptor{chain->
   val request=chain.request();assertEquals("p024-local.invalid",request.url.host)
   val file=File(folder,request.url.encodedPath.removePrefix("/")).canonicalFile
   assertTrue(file.path.startsWith(folder.path+File.separator)&&file.isFile)
   Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Local P024 QA").body(file.readBytes().toResponseBody()).build()
  }.build()
  val manager=DistributionManager(context,UpdateTransport(context,client))
  val probe=manager.probe("https://p024-local.invalid/"+UpdateProtocol.INDEX)
  assertEquals(listOf("p024"),probe.index.packages.map{it.id})
  manager.trust(probe)
  val installer=PackageInstaller(manager)
  val plan=installer.plan(probe.fingerprint+"/"+probe.index.id,"p024")
  installer.install(plan);installer.activate()
 }
}
