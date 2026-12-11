package app.filmmerkezi.tv.core

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.util.Locale

/** Parsed from the verified site manifest. A standalone provider supplies its preparation script. */
internal data class EmbeddedPlaybackPolicy private constructor(
    val origin: String,
    val profile: String,
    private val mediaOrigins: List<MediaOrigin>,
    private val mediaPathPrefix: String,
    val playlistQuery: String?,
    val commonNetwork: Boolean = false,
    val recipe: BrowserRecipe? = null,
) {
    private data class MediaOrigin(val host: String, val wildcard: Boolean)
    val interactive: Boolean get() = profile == "interactive-episode-hls-v1"

    fun allowsMedia(scheme: String?, authority: String?, path: String?): Boolean {
        if (scheme != "https" || authority == null || path == null || !path.startsWith(mediaPathPrefix)) return false
        val relativePath = path.removePrefix(mediaPathPrefix)
        if (!mediaPath.matches(relativePath)) return false
        val host = authority.lowercase(Locale.ROOT)
        if (interactive && !host.endsWith(".uk-traffic-076.com")) return false
        return validHost(host) && if(commonNetwork) app.filmmerkezi.tv.NetworkPermissionGate.allows("$scheme://$authority$path","media") else mediaOrigins.any { rule ->
            if (rule.wildcard) host.endsWith(".${rule.host}") else host == rule.host
        }
    }

    fun isMasterPath(path: String?) = path != null && path.startsWith(mediaPathPrefix) && when (profile) {
        "jwplayer-hls-v1" -> masterPath.matches(path.removePrefix(mediaPathPrefix))
        "dailymotion-hls-v1" -> Regex("[A-Za-z0-9_-]{4,80}\\.m3u8").matches(path.removePrefix(mediaPathPrefix))
        "interactive-episode-hls-v1" -> path.endsWith("/master.m3u8")
        "browser-hls-v1" -> recipe?.let { rule ->
            val file = path.substringAfterLast('/')
            file.endsWith(".m3u8") && (rule.playlistFile == null || file == rule.playlistFile)
        } == true
        else -> false
    }

    fun acceptsPlayer(value: String): Boolean {
        val address = value.toHttpUrlOrNull() ?: return false
        if (address.scheme != "https" || address.host != origin.removePrefix("https://") || address.port != 443 || address.username.isNotEmpty() || address.password.isNotEmpty() || address.fragment != null) return false
        return when (profile) {
            "jwplayer-hls-v1" -> Regex("/v/[A-Za-z0-9_-]+").matches(address.encodedPath) && address.query == null
            "dailymotion-hls-v1" -> {
                if (address.encodedPath != "/player/x7tmt.html") return false
                val names = address.queryParameterNames
                val video = address.queryParameter("video").orEmpty()
                val embedder = address.queryParameter("embedder").orEmpty().toHttpUrlOrNull()
                names == setOf("video", "embedder") && address.queryParameterValues("video").size == 1 &&
                    address.queryParameterValues("embedder").size == 1 && video.matches(Regex("[A-Za-z0-9_-]{6,80}")) &&
                    embedder != null && embedder.scheme == "https" && embedder.host == "www.izle7.com" &&
                    embedder.port == 443 && embedder.query == null && embedder.fragment == null &&
                    Regex("^/kanal7/izle-[0-9]+-[a-z0-9-]+\\.html$").matches(embedder.encodedPath)
            }
            "browser-hls-v1" -> recipe?.accepts(address) == true
            "interactive-episode-hls-v1" -> episodePath.matches(address.encodedPath) && address.query == null
            else -> false
        }
    }

    companion object {
        private val label = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
        private val prefix = Regex("/(?:[A-Za-z0-9_-]+/)+")
        private val mediaPath = Regex("(?:[A-Za-z0-9_-]+/)*[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)*")
        private val masterPath = Regex("[A-Za-z0-9_-]+/master\\.m3u8")
        private val queryName = Regex("[A-Za-z][A-Za-z0-9_]{0,31}")
        private val episodePath = Regex("/dizi/[a-z0-9-]{1,128}/sezon-[0-9]{1,3}/bolum-[0-9]{1,5}/?")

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
            val profile = value.optString("profile")
            val recipe = if (profile == "browser-hls-v1") BrowserRecipe.parse(value.getJSONObject("recipe")) else null
            require(value.keys().asSequence().all { it in setOf("profile", "mediaOrigins", "mediaPathPrefix", "playlistQuery", "commonNetwork", "recipe") })
            require(recipe != null || !value.has("recipe"))
            require(profile in setOf("jwplayer-hls-v1", "dailymotion-hls-v1", "browser-hls-v1", "interactive-episode-hls-v1")) { "Gömülü oynatıcı profili desteklenmiyor" }
            val common=value.optBoolean("commonNetwork",false)
            require(!common||!value.has("mediaOrigins"))
            if (recipe != null) require(common) { "Tarayıcı tarifi ortak ağ politikası gerektirir" }
            if (profile == "dailymotion-hls-v1") require(common && origin.host == "geo.dailymotion.com" && !value.has("playlistQuery"))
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
            if (profile == "dailymotion-hls-v1") require(path == "/cdn/manifest/video/")
            if (profile == "interactive-episode-hls-v1") {
                require(site.optString("id") == "p018" && origin.host == "liderfilmizle.vip" && common && path == "/hls2/" && query == "t")
            }
            if (recipe != null) return EmbeddedPlaybackPolicy("https://" + origin.host, profile, media, path, query, common, recipe)
            return EmbeddedPlaybackPolicy("https://${origin.host}", profile, media, path, query,common)
        }
    }
}
