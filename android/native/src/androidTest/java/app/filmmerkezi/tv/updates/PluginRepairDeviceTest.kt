package app.filmmerkezi.tv.updates

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Isolated package-state tests. Synthetic ZIPs are never loaded as executable plugins. */
class PluginRepairDeviceTest {
    internal class Fixture {
        private val app=InstrumentationRegistry.getInstrumentation().targetContext
        private val folder=File(app.cacheDir,"plugin-repair-test-"+UUID.randomUUID()).apply{mkdirs()}
        val context=object:ContextWrapper(app) {
            override fun getFilesDir()=File(folder,"files").apply{mkdirs()}
            override fun getCacheDir()=File(folder,"cache").apply{mkdirs()}
            override fun getDatabasePath(name:String)=File(folder,"databases/$name").apply{parentFile!!.mkdirs()}
            override fun getApplicationContext():Context=this
        }
        private val pair=KeyPairGenerator.getInstance("RSA").apply{initialize(2048)}.generateKeyPair()
        private val publicKey=Base64.getEncoder().encodeToString(pair.public.encoded)
        private val publisher=UpdateProtocol.fingerprint(publicKey)
        private val rootUrl="https://repair-fixture.invalid/"
        val repoKey="$publisher/repair-test"
        val identity="$publisher/repair-site"
        val replies=mutableMapOf<String,ByteArray>()
        var failIndex=false
        var failArtifact=false
        var artifactDownloads=0
        private fun signature(raw:ByteArray)=Base64.getEncoder().encodeToString(Signature.getInstance("SHA256withRSA").run{
            initSign(pair.private);update(raw);sign()
        })
        private fun archive(version:String):ByteArray {
            val bytes=ByteArrayOutputStream()
            ZipOutputStream(bytes).use { zip ->
                zip.putNextEntry(ZipEntry("classes.dex"))
                zip.write("synthetic-repair-fixture-$version".toByteArray())
                zip.closeEntry()
            }
            return bytes.toByteArray()
        }
        private fun manifest(version:String,artifact:ByteArray)=JSONObject()
            .put("schemaVersion",1).put("platform","android").put("runtime",UpdateProtocol.RUNTIME)
            .put("sdkMin",1).put("sdkMax",2).put("id","repair-site").put("version",version)
            .put("type","site").put("name","Repair fixture").put("minAppVersionCode",1).put("minSdk",23)
            .put("entryClass","app.filmmerkezi.addon.RepairEntry")
            .put("site",JSONObject().put("id","repair-site").put("name","Fixture").put("base",rootUrl))
            .put("origins",JSONArray().put(rootUrl.trimEnd('/')))
            .put("artifact",JSONObject().put("path","packages/repair-site/$version/plugin.jar")
                .put("sha256",UpdateProtocol.sha(artifact)).put("size",artifact.size))
        val newArtifact=archive("2.0.0")
        private val oldArtifact=archive("1.0.0")
        private val oldManifest=manifest("1.0.0",oldArtifact).toString().toByteArray()
        private val nextManifest=manifest("2.0.0",newArtifact).toString().toByteArray()
        private val index=JSONObject().put("schemaVersion",1).put("platform","android").put("runtime",UpdateProtocol.RUNTIME)
            .put("id","repair-test").put("name","Repair test").put("publicKey",publicKey).put("revision",1)
            .put("packages",JSONArray().put(JSONObject().put("id","repair-site").put("version","2.0.0")
                .put("type","site").put("name","Repair fixture").put("minAppVersionCode",1)
                .put("manifest","packages/repair-site/2.0.0/manifest.json").put("manifestSha256",UpdateProtocol.sha(nextManifest))))
            .toString().toByteArray()
        private val client=OkHttpClient.Builder().addInterceptor { chain ->
            val path=chain.request().url.encodedPath.removePrefix("/")
            val artifact=path.endsWith("plugin.jar")
            if(artifact)artifactDownloads++
            val failed=failIndex&&path==UpdateProtocol.INDEX||failArtifact&&artifact
            val bytes=replies[path]
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if(failed)503 else if(bytes==null)404 else 200).message("Fixture")
                .body((if(failed)ByteArray(0)else bytes?:ByteArray(0)).toResponseBody()).build()
        }.build()
        fun manager(packageSpace:(File)->Long={it.usableSpace})=DistributionManager(context,UpdateTransport(context,client),publicKey,packageSpace)
        fun advanceRevision(value:Long){
            val raw=JSONObject(index.toString(Charsets.UTF_8)).put("revision",value).toString().toByteArray()
            replies[UpdateProtocol.INDEX]=raw
            replies[UpdateProtocol.INDEX.removeSuffix(".json")+".sig"]=signature(raw).toByteArray()
        }
        val preserved=DataTransferStore.DATABASES.map{context.getDatabasePath(it)}+
            listOf(File(context.filesDir,"user-iptv.json"),File(context.filesDir,"settings-sentinel.json"))
        init {
            replies[UpdateProtocol.INDEX]=index
            replies[UpdateProtocol.INDEX.removeSuffix(".json")+".sig"]=signature(index).toByteArray()
            replies["packages/repair-site/2.0.0/manifest.json"]=nextManifest
            replies["packages/repair-site/2.0.0/manifest.sig"]=signature(nextManifest).toByteArray()
            replies["packages/repair-site/2.0.0/plugin.jar"]=newArtifact
            preserved.forEach{it.parentFile!!.mkdirs();it.writeText("keep-${it.name}")}
        }
        suspend fun installOld(manager:DistributionManager) {
            val repo=JSONObject().put("key",repoKey).put("id","repair-test").put("name","Fixture")
                .put("fingerprint",publisher).put("publicKey",publicKey).put("url",rootUrl+UpdateProtocol.INDEX)
                .put("enabled",true).put("revision",1).put("indexHash",UpdateProtocol.sha(index))
                .put("index",index.toString(Charsets.UTF_8)).put("signature",signature(index)).put("versionHashes",JSONObject())
            val entry=JSONObject().put("repo",repoKey).put("manifest",oldManifest.toString(Charsets.UTF_8))
                .put("signature",signature(oldManifest)).put("artifact",UpdateProtocol.sha(oldArtifact)).put("enabled",false)
            manager.store.commit{it.getJSONObject("repositories").put(repoKey,repo);it.getJSONObject("packages").put(identity,entry)}
            File(manager.store.directory,"objects").mkdirs()
            File(manager.store.directory,"objects/${UpdateProtocol.sha(oldArtifact)}.jar").writeBytes(oldArtifact)
        }
        suspend fun corruptCurrentMetadata(manager:DistributionManager) {
            val altered=JSONObject(nextManifest.toString(Charsets.UTF_8)).put("name","Altered local record")
            manager.store.commit { state ->state.getJSONObject("packages").getJSONObject(identity)
                .put("manifest",altered.toString()).put("signature",signature(nextManifest)).put("artifact",UpdateProtocol.sha(newArtifact)) }
            File(manager.store.directory,"objects/${UpdateProtocol.sha(newArtifact)}.jar").writeBytes(newArtifact)
        }
        fun corruptOld(manager:DistributionManager) {
            File(manager.store.directory,"objects/${UpdateProtocol.sha(oldArtifact)}.jar").writeText("corrupt")
        }
        suspend fun addHealthy(manager:DistributionManager):String {
            val artifact=archive("healthy")
            val metadata=manifest("1.0.0",artifact).put("id","healthy-site")
                .put("site",JSONObject().put("id","healthy-site").put("name","Healthy").put("base",rootUrl))
            metadata.getJSONObject("artifact").put("path","packages/healthy-site/1.0.0/plugin.jar")
            val raw=metadata.toString().toByteArray()
            val key="$publisher/healthy-site"
            val record=JSONObject().put("repo",repoKey).put("manifest",raw.toString(Charsets.UTF_8))
                .put("signature",signature(raw)).put("artifact",UpdateProtocol.sha(artifact)).put("enabled",true)
            manager.store.commit{it.getJSONObject("packages").put(key,record)}
            File(manager.store.directory,"objects/${UpdateProtocol.sha(artifact)}.jar").writeBytes(artifact)
            return key
        }
        suspend fun await(manager:DistributionManager) {
            withTimeout(30000){while(manager.pluginInstall.value.busy)delay(20)}
        }
        fun assertPreserved()=preserved.forEach{assertEquals("keep-${it.name}",it.readText())}
        fun close(){folder.deleteRecursively();client.dispatcher.executorService.shutdown()}
    }

    @Test fun resetReinstallsWithoutTouchingUserStorage()=runBlocking {
        val f=Fixture()
        try {
            val manager=f.manager();f.installOld(manager)
            File(manager.store.directory,"objects/${UpdateProtocol.sha(f.newArtifact)}.jar").writeBytes(f.newArtifact)
            manager.startPluginRepair(true){true};f.await(manager)
            assertNull(manager.pluginInstall.value.failure)
            assertTrue(PackageInstaller(manager).jobSummary().complete)
            assertEquals(1,f.artifactDownloads)
            PackageInstaller(manager).stageReady(true)
            val prepared=manager.store.snapshot().getJSONObject("pending").getJSONObject(f.identity)
            assertFalse(prepared.getBoolean("enabled"))
            assertEquals("2.0.0",JSONObject(prepared.getString("manifest")).getString("version"))
            assertEquals(1,manager.repositories().size)
            f.assertPreserved()
        } finally {f.close()}
    }

    @Test fun interruptedDownloadResumesFromPersistentRepairJob()=runBlocking {
        val f=Fixture()
        try {
            val manager=f.manager();f.installOld(manager);f.failArtifact=true
            manager.startPluginRepair(false){true};f.await(manager)
            assertTrue(manager.store.snapshot().has("pluginRepair"))
            assertFalse(PackageInstaller(manager).jobSummary().complete)
            f.failArtifact=false
            val reopened=f.manager()
            reopened.startPluginRepair(false){true};f.await(reopened)
            assertNull(reopened.pluginInstall.value.failure)
            assertTrue(PackageInstaller(reopened).jobSummary().complete)
            f.assertPreserved()
        } finally {f.close()}
    }

    @Test fun repositoryFailureAndPlaybackLeaveInstalledStateIntact()=runBlocking {
        val f=Fixture()
        try {
            val manager=f.manager();f.installOld(manager)
            val before=manager.store.snapshot().getJSONObject("packages").toString()
            manager.startPluginRepair(true){false};f.await(manager)
            assertNotNull(manager.pluginInstall.value.failure)
            assertEquals(before,manager.store.snapshot().getJSONObject("packages").toString())
            f.failIndex=true
            manager.startPluginRepair(true){true};f.await(manager)
            assertNotNull(manager.pluginInstall.value.failure)
            assertEquals(before,manager.store.snapshot().getJSONObject("packages").toString())
            assertFalse(manager.store.snapshot().has("pluginRepair"))
            f.assertPreserved()
        } finally {f.close()}
    }
}
