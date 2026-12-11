package app.filmmerkezi.tv.updates

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LiveChannelsTest {
    private fun list(url:String)="""#EXTM3U
        |#EXTINF:-1 tvg-id="star.tr" group-title="Türkiye, Ulusal",Star TV
        |$url
        |#EXTINF:-1,atv
        |#EXTFM-WEB
        |https://www.atv.com.tr/canli-yayin
        |#EXTINF:-1,HTTP
        |http://example.com/a.m3u8
        |#EXTINF:-1,Credential
        |https://u:p@example.com/a.m3u8
        |#EXTINF:-1,Unmarked web page
        |https://example.com/play
        |""".trimMargin()

    @Test fun playlistSeparatesMediaAndWebAndKeepsIdsAcrossAddressChanges(){
        val a=LiveChannels.parse(list("https://a.example.com/one.m3u8?x=1"),"publisher/iptv001")
        val b=LiveChannels.parse(list("https://b.example.com/two.m3u8"),"publisher/iptv001")
        assertEquals(listOf("Star TV","atv"),a.map{it.name})
        assertEquals("Türkiye, Ulusal",a[0].group)
        assertFalse(a[0].web)
        assertTrue(a[1].web)
        assertEquals(a.map{it.id},b.map{it.id})
    }

    @Test fun dataArchiveCannotContainDex(){
        val file=kotlin.io.path.createTempFile().toFile()
        try {
            fun write(vararg names:String)=ZipOutputStream(file.outputStream()).use{zip->
                names.forEach{
                    zip.putNextEntry(ZipEntry(it))
                    zip.write(list("https://example.com/live.m3u8").toByteArray())
                    zip.closeEntry()
                }
            }
            write("channels.m3u")
            assertEquals(2,LiveChannels.readPackage(file,"iptv001").size)
            write("channels.m3u","classes.dex")
            assertTrue(runCatching{LiveChannels.readPackage(file,"iptv001")}.isFailure)
        } finally { file.delete() }
    }

    @Test fun iptvCannotDeclareExecutableEntryOrUseSiteCode(){
        val m=JSONObject("""{"schemaVersion":1,"platform":"android","runtime":"iptv-m3u-v1","sdkMin":1,"sdkMax":2,
            "id":"iptv001","type":"iptv","version":"3.0.0","name":"iptv001","minAppVersionCode":54,"minSdk":23,
            "minNetworkPolicyRevision":1,"artifact":{"path":"packages/iptv001/3.0.0/channels.zip","size":20,"sha256":"${"0".repeat(64)}"}}""")
        fun read()=UpdateProtocol.module(m.toString().toByteArray())
        val module=read()
        assertEquals("",module.entry)
        assertEquals(UpdateProtocol.IPTV_SCHEMA,module.repositorySchema)
        assertFalse(module.standalone)
        assertFalse(UpdateProtocol.isInstallable("resolver"))
        assertTrue(UpdateProtocol.isInstallable(module.type))
        m.put("entryClass","app.filmmerkezi.addon.Entry")
        assertTrue(runCatching(::read).isFailure)
        m.remove("entryClass")
        val wrongRuntime=JSONObject(m.toString()).put("schemaVersion",3).put("runtime","kotlin-dex-v3")
            .put("sdkMin",3).put("sdkMax",4)
        assertTrue(runCatching{UpdateProtocol.module(wrongRuntime.toString().toByteArray())}.isFailure)
        m.put("id","p001")
        assertTrue(runCatching(::read).isFailure)
    }
}
