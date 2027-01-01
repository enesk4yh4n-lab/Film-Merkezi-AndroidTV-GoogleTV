package app.filmmerkezi.tv.updates

import app.filmmerkezi.tv.core.ResolvedSource

/** Each playback owns a new map; neither a previous source nor the shared HTTP client is mutated. */
internal object IptvRequestHeaders {
    const val DEFAULT_AGENT = "Mozilla/5.0 (Linux; Android 9; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    fun build(channel:LiveChannel,source:ResolvedSource?=null,referer:String=""):Map<String,String> {
        val values=linkedMapOf<String,String>()
        fun put(key:String,value:String) {
            val existing=values.keys.firstOrNull{it.equals(key,true)}
            if(existing!=null)values.remove(existing)
            values[when {key.equals("User-Agent",true)->"User-Agent";key.equals("Referer",true)->"Referer";else->key}]=value
        }
        put("User-Agent",DEFAULT_AGENT)
        source?.headers?.forEach(::put)
        source?.userAgent?.takeIf(String::isNotBlank)?.let{put("User-Agent",it)}
        referer.takeIf(String::isNotBlank)?.let{put("Referer",it)}
        channel.requestHeaders.forEach(::put)
        return values.toMap()
    }
}
