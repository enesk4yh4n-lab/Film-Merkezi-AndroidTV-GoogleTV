package app.filmmerkezi.tv.updates

import app.filmmerkezi.tv.pluginapi.PluginHost
import org.json.JSONObject

/** Versioned control messages; media bytes never travel through this dispatcher. */
internal class PluginHostServices(private val host: PluginHost,
    private val browser:((String,String)->String)?=null,
    private val assets:((String,String)->String)?=null,
    private val preferences:((String,String)->String)?=null) {
    fun call(service: String, version: Int, method: String, payload: String): String {
        require(PluginServiceContract.hostServices[service] == version) {
            "Eklenti hizmeti desteklenmiyor: $service v$version"
        }
        return when (service) {
            "browser" -> (browser?:error("Tarayıcı hizmeti bu ortamda kullanılamıyor"))(method,payload)
            "assets" -> (assets?:error("Varlık hizmeti bu ortamda kullanılamıyor"))(method,payload)
            "preferences" -> (preferences?:error("Tercih hizmeti bu ortamda kullanılamıyor"))(method,payload)
            "media" -> {
                require(method=="capabilities")
                JSONObject().put("types",org.json.JSONArray(listOf("hls","dash","mp4","webm")))
                    .put("requestRenewal",1).put("sequentialParts",true)
                    .put("transportRequirements",org.json.JSONArray(listOf("http1","http1-api-max-{api}","http-referer-from-subtitles"))).toString()
            }
            "network" -> { require(method == "request"); host.request(payload) }
            "storage" -> {
                require(method in setOf("get", "put", "remove"))
                val args = JSONObject(payload)
                val value = host.storage(method, args.getString("key"), args.optString("value"))
                JSONObject().put("value", value).toString()
            }
            "components" -> {
                require(method == "call")
                val args = JSONObject(payload)
                host.resolver(args.getString("id"), args.getString("operation"), args.getJSONObject("payload").toString())
            }
            "cancellation" -> {
                require(method == "status")
                JSONObject().put("cancelled", host.cancelled()).toString()
            }
            else -> error("Eklenti hizmeti desteklenmiyor")
        }
    }
}
