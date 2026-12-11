package app.filmmerkezi.tv.core

import okhttp3.HttpUrl
import org.json.JSONObject

/** Bounded path/query constraints and a script authenticated with the site manifest. */
internal class BrowserRecipe private constructor(
    private val path: String,
    private val pathIsPrefix: Boolean,
    private val queryKeys: Set<String>,
    val playlistFile: String?,
    val script: String,
    val postSuffix: String?,
) {
    fun accepts(url: HttpUrl): Boolean {
        val candidate = url.encodedPath
        val matchingPath = if (pathIsPrefix) {
            candidate.startsWith(path) && suffix.matches(candidate.removePrefix(path))
        } else candidate == path
        return matchingPath && url.queryParameterNames == queryKeys &&
            queryKeys.all { key -> url.queryParameterValues(key).singleOrNull()?.let { it.isNotBlank() && it.length <= 2048 } == true }
    }

    companion object {
        private val suffix = Regex("[A-Za-z0-9_-]{1,128}")
        private val pathRule = Regex("/[A-Za-z0-9_./-]{1,127}")
        private val name = Regex("[A-Za-z][A-Za-z0-9_]{0,31}")
        private val playlist = Regex("[A-Za-z0-9_-]{1,80}\\.m3u8")

        fun parse(value: JSONObject): BrowserRecipe {
            require(value.keys().asSequence().all { it in setOf("entryPath", "pathIsPrefix", "queryKeys", "playlistFile", "script", "sameOriginPostSuffix") })
            val path = value.getString("entryPath")
            val prefix = value.optBoolean("pathIsPrefix")
            require(pathRule.matches(path) && path.split('/').none { it == "." || it == ".." } && !path.contains("//"))
            require(!prefix || path.endsWith('/'))
            val array = value.getJSONArray("queryKeys")
            require(array.length() <= 8)
            val keys = List(array.length()) { array.getString(it) }
            require(keys.distinct().size == keys.size && keys.all(name::matches))
            val file = value.optString("playlistFile").ifBlank { null }
            require(file == null || playlist.matches(file))
            val script = value.getString("script")
            require(script.isNotBlank() && script.toByteArray(Charsets.UTF_8).size <= 16 * 1024)
            val post = value.optString("sameOriginPostSuffix").ifBlank { null }
            require(post == null || Regex("/[A-Za-z0-9_-]{1,32}").matches(post))
            require(post == null || !script.contains("</script", ignoreCase = true))
            return BrowserRecipe(path, prefix, keys.toSet(), file, script, post)
        }
    }
}
