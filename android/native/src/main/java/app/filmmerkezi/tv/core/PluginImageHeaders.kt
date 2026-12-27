package app.filmmerkezi.tv.core

import org.json.JSONObject

/** Signed static image request metadata; transient authentication does not belong in a manifest. */
internal object PluginImageHeaders {
    fun parse(site:JSONObject):Map<String,String> {
        if(!site.has("imageHeaders"))return emptyMap()
        val value=site.getJSONObject("imageHeaders")
        require(value.length()<=16)
        val names=mutableSetOf<String>()
        return value.keys().asSequence().associate { name->
            require(name.matches(Regex("[A-Za-z0-9-]{1,64}"))&&names.add(name.lowercase()))
            require(name.lowercase() !in setOf("cookie","authorization","host","connection","content-length","proxy-authorization","proxy-connection"))
            val text=value.get(name)
            require(text is String&&text.length in 1..2048&&!text.any{it<' '||it=='\u007f'})
            name.lowercase().split('-').joinToString("-"){it.replaceFirstChar(Char::uppercase)} to text
        }
    }
}
