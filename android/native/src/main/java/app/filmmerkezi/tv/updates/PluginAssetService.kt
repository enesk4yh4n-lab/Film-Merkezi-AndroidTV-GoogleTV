package app.filmmerkezi.tv.updates

import java.io.File
import java.util.Base64
import java.util.zip.ZipFile
import org.json.JSONObject

/** Reads data from the already signature/hash-verified module; never extracts ZIP paths. */
internal class PluginAssetService(private val artifact:File) {
    fun call(method:String,payload:String):String {
        require(method=="read") { "Varlık işlemi desteklenmiyor" }
        val args=JSONObject(payload)
        val path=UpdateProtocol.path(args.getString("path"))
        require(path.startsWith("assets/")&&!path.endsWith('/')) { "Paket varlığı assets/ altında olmalı" }
        val encoding=args.optString("encoding","utf8")
        require(encoding in setOf("utf8","base64"))
        val bytes=ZipFile(artifact).use { zip->
            val entry=zip.getEntry(path)?:error("Paket varlığı bulunamadı")
            require(!entry.isDirectory&&entry.size<=512*1024) { "Paket varlığı boyut sınırı" }
            zip.getInputStream(entry).use { input->
                val output=java.io.ByteArrayOutputStream()
                val buffer=ByteArray(8192)
                while(true){val count=input.read(buffer);if(count<0)break
                    require(output.size()+count<=512*1024) { "Paket varlığı boyut sınırı" }
                    output.write(buffer,0,count)}
                output.toByteArray()
            }
        }
        val body=if(encoding=="base64")Base64.getEncoder().encodeToString(bytes) else bytes.toString(Charsets.UTF_8).also {
            require(it.toByteArray(Charsets.UTF_8).contentEquals(bytes)) { "Paket varlığı UTF-8 değil" }
        }
        return JSONObject().put("body",body).put("encoding",encoding).put("size",bytes.size).toString()
    }
}
