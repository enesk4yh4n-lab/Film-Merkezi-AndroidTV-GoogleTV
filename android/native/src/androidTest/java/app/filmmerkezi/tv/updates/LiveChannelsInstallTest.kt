package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.core.Sites
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class LiveChannelsInstallTest {
    @Test fun signedPlaylistUsesInstallerAndRemainsOutsideCatalogSites() = runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("app.filmmerkezi.tv.qa.iptv",context.packageName)
        val root=File(context.filesDir,"iptv001-qa").canonicalFile
        val normalRoot=File(context.filesDir,"p025-sinetopya-qa").canonicalFile
        val transport=OkHttpClient.Builder().addInterceptor{chain->
            val req=chain.request()
            val source=when(req.url.host){
                "qa-iptv.invalid"->root
                "qa-sinetopya.invalid"->normalRoot
                else->error("Unexpected fixture host")
            }
            val file=File(source,req.url.encodedPath.removePrefix("/")).canonicalFile
            require(file.path.startsWith(source.path+File.separator)&&file.isFile)
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200)
                .message("Local fixture").body(file.readBytes().toResponseBody()).build()
        }.build()
        val distribution=DistributionManager(context,UpdateTransport(context,transport))
        val probe=distribution.probe("https://qa-iptv.invalid/"+UpdateProtocol.INDEX)
        assertEquals(UpdateProtocol.IPTV_SCHEMA,probe.index.schema)
        distribution.trust(probe)
        val key=probe.fingerprint+"/"+probe.index.id
        val installer=PackageInstaller(distribution)
        val iptv=installer.plan(key,"iptv001").single()
        assertEquals("iptv",iptv.manifest.type)
        assertTrue(iptv.manifest.artifact.endsWith("/channels.zip"))
        val normal=distribution.probe("https://qa-sinetopya.invalid/"+UpdateProtocol.INDEX)
        assertEquals(3,normal.index.schema)
        distribution.trust(normal)
        val plan=listOf(iptv)+installer.plan(normal.fingerprint+"/"+normal.index.id,"p025")
        assertTrue(distribution.catalog().plugins.any{it.entry.id=="iptv001"})
        val existing=installer.job()
        if(existing.isEmpty())installer.beginJob(plan)
        else assertEquals(plan.map{it.identity}.toSet(),existing.map{it.key}.toSet())
        installer.downloadJob{}
        assertTrue(distribution.lastIssue,installer.job().all{it.status=="ready"})
        installer.stageReady(requireAll=true)
        assertFalse(LiveChannels.installed(distribution).any{it.web&&it.name=="Star TV"})
        installer.activate()
        ModuleRuntime.register(distribution.store.snapshot())
        val channels=LiveChannels.installed(distribution)
        assertTrue(channels.size>=100)
        println("IPTV visible channel count: "+channels.size)
        assertEquals(setOf("Star TV","atv"),channels.filter{it.web}.map{it.name}.toSet())
        assertTrue(Sites.all.none{it.id=="iptv001"})
        assertTrue(Sites.all.any{it.id=="p025"})
        val channel=channels.first{!it.web&&!app.filmmerkezi.tv.NetworkPermissionGate.allows(it.url,"media")}
        assertTrue(CommonPolicyRuntime.iptvPolicy(distribution.store.snapshot(),channel.repository)
            .allows(channel.url,CommonNetworkPolicy.Use.MEDIA))
        assertTrue(app.filmmerkezi.tv.NetworkPermissionGate.allows("https://sinetopya.com/club","site"))
    }
}
