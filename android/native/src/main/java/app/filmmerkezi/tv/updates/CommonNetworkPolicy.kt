package app.filmmerkezi.tv.updates

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.security.PublicKey
import java.security.Signature

/** Shared URL rules from a publisher-verified v2 repository policy. */
internal class CommonNetworkPolicy private constructor(
    val revision: Long,
    private val rules: List<Rule>,
    val publicLiveMedia: Boolean = false,
) {
    enum class Use { SITE, IMAGE, PLAYER, SCRIPT, API, MEDIA, SUBTITLE }
    private data class Rule(val host: Regex, val uses: Set<Use>, val paths: Set<String>?)
    private val hostRules=java.util.concurrent.ConcurrentHashMap<String,List<Rule>>()

    fun allows(address: String, use: Use): Boolean = allowsAny(address,setOf(use))
    internal fun withPublicLiveMedia() = CommonNetworkPolicy(revision, rules, true)
    internal fun allowsAny(address:String,uses:Set<Use>):Boolean {
        val url = address.toHttpUrlOrNull() ?: return false
        if (url.scheme != "https" || url.port != 443 || url.username.isNotEmpty() ||
            url.password.isNotEmpty() || url.fragment != null || !url.host.split('.').all(label::matches)) return false
        val candidates=hostRules[url.host]?:rules.filter{it.host.matches(url.host)}.also{
            if(hostRules.size>=128)hostRules.clear()
            hostRules[url.host]=it
        }
        return candidates.any { rule -> rule.uses.any{it in uses} &&
            (rule.paths == null || url.encodedPath in rule.paths) }
    }

    companion object {
        private const val MAX_BYTES = 256 * 1024
        private val label = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")

        /** Trust key must come from the caller's pinned publisher, never from this document. */
        fun verify(raw: ByteArray, signature: ByteArray, pinnedKey: PublicKey, minimumRevision: Long): CommonNetworkPolicy {
            require(raw.size <= MAX_BYTES && signature.size <= 1024)
            require(Signature.getInstance("SHA256withRSA").run {
                initVerify(pinnedKey); update(raw); verify(signature)
            }) { "Ortak ağ politikası imzası geçersiz" }
            return parse(raw).also { require(it.revision > minimumRevision) { "Politika revizyonu ilerlemiyor" } }
        }

        internal fun parse(raw: ByteArray): CommonNetworkPolicy {
            require(raw.size in 1..MAX_BYTES)
            val text = raw.toString(Charsets.UTF_8)
            require(text.toByteArray(Charsets.UTF_8).contentEquals(raw)) { "Geçersiz UTF-8" }
            val obj = JSONObject(text)
            obj.only("schemaVersion", "revision", "rules")
            require(obj.get("schemaVersion") == 1)
            val revision = obj.get("revision")
            require(revision is Int || revision is Long)
            val number = (revision as Number).toLong()
            require(number > 0)
            val array = obj.getJSONArray("rules")
            require(array.length() in 1..1024)
            val ids = mutableSetOf<String>()
            val rules = (0 until array.length()).map { i ->
                val entry = array.getJSONObject(i)
                entry.only("id", "host", "match", "uses", "exactPaths")
                val id = entry.getString("id")
                require(id.matches(Regex("[a-z0-9][a-z0-9-]{0,63}")) && ids.add(id))
                val host = entry.getString("host")
                val mode = entry.getString("match")
                val plain = when (mode) {
                    "numbered" -> host.replace("{n}", "1")
                    "label-wildcard" -> host.replace("*", "example")
                    "numbered-label" -> host.replace("{n}", "1").replace("*", "example")
                    "suffix-wildcard" -> host.removePrefix("*.").replace("*", "com")
                    else -> host
                }
                require(plain.length <= 253 && plain.split('.').all(label::matches))
                require("https://$plain".toHttpUrl().topPrivateDomain() != null)
                val matcher = when (mode) {
                    "exact" -> { require('{' !in host); Regex(Regex.escape(host)) }
                    "subdomains" -> {
                        require('{' !in host)
                        Regex("(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+" + Regex.escape(host))
                    }
                    "numbered" -> {
                        require(host.split("{n}").size in 2..3)
                        Regex(host.split("{n}").joinToString("[0-9]{1,6}") { Regex.escape(it) })
                    }
                    "label-wildcard" -> {
                        val parts = host.split('.')
                        require(parts.count { it == "*" } == 1 && host.count { it == '*' } == 1)
                        require(parts.size >= 3 && parts.last() != "*")
                        // The wildcard must not replace the public suffix itself.
                        val suffix = parts.drop(parts.indexOf("*") + 1).joinToString(".")
                        require(suffix.isNotEmpty() && suffix.split('.').all(label::matches))
                        Regex(parts.joinToString("\\.") {
                            if (it == "*") "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?" else Regex.escape(it)
                        })
                    }
                    "numbered-label" -> {
                        require(host.split("{n}").size in 2..3 && host.count { it == '*' } == 1)
                        val parts = host.split('.')
                        require(parts.size >= 3 && '*' !in parts.last() && "{n}" !in parts.last())
                        val variable = parts.indexOfFirst { '*' in it }
                        require("{n}" in parts[variable])
                        require(parts.drop(variable + 1).size >= 2)
                        Regex(host.split(Regex("(?=\\{n\\}|\\*)|(?<=\\{n\\}|\\*)")).joinToString("") {
                            when (it) {
                                "{n}" -> "[0-9]{1,6}"
                                "*" -> "[a-z0-9-]{1,63}"
                                else -> Regex.escape(it)
                            }
                        })
                    }
                    "suffix-wildcard" -> {
                        val base = host.removePrefix("*.")
                        val parts = base.split('.')
                        require(parts.size in 2..3 && parts.drop(1).all { it == "*" } && label.matches(parts.first()))
                        val subdomains = if (host.startsWith("*."))
                            "(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+" else ""
                        Regex(subdomains + Regex.escape(parts.first()) + "\\.[a-z]{2,63}".repeat(parts.size - 1))
                    }
                    else -> error("Alan adı eşleşme türü desteklenmiyor")
                }
                val uses = entry.getJSONArray("uses")
                require(uses.length() in 1..Use.entries.size)
                val purposes = (0 until uses.length()).map { Use.valueOf(uses.getString(it).uppercase(java.util.Locale.ROOT)) }
                require(purposes.distinct().size == purposes.size)
                val paths = if (entry.has("exactPaths")) {
                    val values = entry.getJSONArray("exactPaths")
                    require(values.length() in 1..64)
                    (0 until values.length()).map { j ->
                        values.getString(j).also { p ->
                            require(p.startsWith('/') && p.length <= 512)
                            val u = ("https://example.com$p").toHttpUrl()
                            require(u.host == "example.com" && u.encodedPath == p && u.query == null && u.fragment == null)
                        }
                    }.also { require(it.distinct().size == it.size) }.toSet()
                } else null
                Rule(matcher, purposes.toSet(), paths)
            }
            return CommonNetworkPolicy(number, rules)
        }

        private fun JSONObject.only(vararg names: String) {
            require(keys().asSequence().all { it in names }) { "Bilinmeyen politika alanı" }
        }
    }
}
