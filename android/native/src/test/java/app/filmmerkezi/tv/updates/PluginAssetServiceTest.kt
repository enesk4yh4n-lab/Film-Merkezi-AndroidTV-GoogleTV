package app.filmmerkezi.tv.updates

import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PluginAssetServiceTest {
    @Test fun signedPackageDataCanBeReadWithoutAnApkResource() {
        val file=Files.createTempFile("fm-assets-",".jar").toFile()
        try {
            ZipOutputStream(file.outputStream()).use{zip->
                for((name,body)in mapOf("assets/config.json" to "{\"language\":\"tr\"}".toByteArray(),
                    "assets/icon.bin" to byteArrayOf(0,-1,1),"classes.dex" to byteArrayOf(1))) {
                    zip.putNextEntry(ZipEntry(name));zip.write(body);zip.closeEntry()
                }
            }
            val service=PluginAssetService(file)
            val text=JSONObject(service.call("read","""{"path":"assets/config.json"}"""))
            assertEquals("tr",JSONObject(text.getString("body")).getString("language"))
            assertEquals("AP8B",JSONObject(service.call("read","""{"path":"assets/icon.bin","encoding":"base64"}""")).getString("body"))
            for(path in listOf("classes.dex","../state.json","assets/../../state.json","assets/missing.json"))
                assertThrows(Exception::class.java) { service.call("read",JSONObject().put("path",path).toString()) }
        } finally { file.delete() }
    }
}
