package app.filmmerkezi.tv.core

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.util.Locale

/** Parsed from the verified site manifest. The APK owns the player profile and its script. */
internal data class EmbeddedPlaybackPolicy private constructor(
    val origin: String,
    private val mediaOrigins: List<MediaOrigin>,
    private val mediaPathPrefix: String,
    val playlistQuery: String?,
    val commonNetwork: Boolean = false,
) {
    private data class MediaOrigin(val host: String, val wildcard: Boolean)

    fun allowsMedia(scheme: String?, authority: String?, path: String?): Boolean {
        if (scheme != "https" || authority == null || path == null || !path.startsWith(mediaPathPrefix)) return false
        val relativePath = path.removePrefix(mediaPathPrefix)
        if (!mediaPath.matches(relativePath)) return false
        val host = authority.lowercase(Locale.ROOT)
        return validHost(host) && if(commonNetwork) app.filmmerkezi.tv.NetworkPermissionGate.allows("$scheme://$authority$path","media") else mediaOrigins.any { rule ->
            if (rule.wildcard) host.endsWith(".${rule.host}") else host == rule.host
        }
    }

    fun isMasterPath(path: String?) =
        path != null && path.startsWith(mediaPathPrefix) && masterPath.matches(path.removePrefix(mediaPathPrefix))

    companion object {
        private val label = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
        private val prefix = Regex("/(?:[A-Za-z0-9_-]+/)+")
        private val mediaPath = Regex("(?:[A-Za-z0-9_-]+/)*[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)*")
        private val masterPath = Regex("[A-Za-z0-9_-]+/master\\.m3u8")
        private val queryName = Regex("[A-Za-z][A-Za-z0-9_]{0,31}")

        private fun validHost(host: String) = host.length in 3..253 && '.' in host &&
            host.split('.').all(label::matches) && host.substringAfterLast('.').let { tld ->
                tld !in setOf("local", "localhost") && tld.any { it in 'a'..'z' }
            }

        private fun parseOrigin(value: Any, allowWildcard: Boolean): MediaOrigin {
            require(value is String && value.startsWith("https://")) { "Gömülü oynatıcı için HTTPS adresi gerekli" }
            val authority = value.removePrefix("https://")
            val wildcard = authority.startsWith("*.")
            val host = authority.removePrefix("*.")
            require((allowWildcard || !wildcard) && validHost(host) &&
                "https://$host".toHttpUrl().topPrivateDomain() != null) { "Gömülü oynatıcı alan adı geçersiz" }
            return MediaOrigin(host, wildcard)
        }

        fun fromManifest(site: JSONObject): EmbeddedPlaybackPolicy? {
            if (!site.has("embeddedPlayback")) return null
            val origin = parseOrigin(site.get("browserPlaybackOrigin"), allowWildcard = false)
            val value = site.getJSONObject("embeddedPlayback")
            require(value.keys().asSequence().all { it in setOf("profile", "mediaOrigins", "mediaPathPrefix", "playlistQuery", "commonNetwork") })
            require(value.get("profile") == "jwplayer-hls-v1") { "Gömülü oynatıcı profili desteklenmiyor" }
            val common=value.optBoolean("commonNetwork",false)
            require(!common||!value.has("mediaOrigins"))
            val array = if(common)org.json.JSONArray()else value.getJSONArray("mediaOrigins")
            require(common||array.length() in 1..8)
            val media = (0 until array.length()).map { parseOrigin(array.get(it), allowWildcard = true) }
            require(media.distinct().size == media.size)
            val path = value.get("mediaPathPrefix")
            require(path is String && path.length <= 128 && prefix.matches(path))
            val query = if (value.has("playlistQuery")) {
                val name = value.get("playlistQuery")
                require(name is String && queryName.matches(name))
                name
            } else null
            return EmbeddedPlaybackPolicy("https://${origin.host}", media, path, query,common)
        }
    }
}
