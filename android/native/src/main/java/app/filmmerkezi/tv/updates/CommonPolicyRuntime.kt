package app.filmmerkezi.tv.updates

import app.filmmerkezi.tv.NetworkPermissionGate
import app.filmmerkezi.tv.core.Sites
import app.filmmerkezi.tv.core.SiteAddresses
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.util.Locale

/** Signed policy bytes are persisted atomically with their repository index. */
internal object CommonPolicyRuntime {
    private val cache = java.util.concurrent.ConcurrentHashMap<String, CommonNetworkPolicy>()
    private val pluginUses=CommonNetworkPolicy.Use.entries.toSet()
    private val playbackUses=setOf(CommonNetworkPolicy.Use.MEDIA,CommonNetworkPolicy.Use.SUBTITLE,CommonNetworkPolicy.Use.IMAGE)
    fun policy(repo: JSONObject): CommonNetworkPolicy {
        val record = repo.getJSONObject("networkPolicy")
        val raw = record.getString("raw").toByteArray(Charsets.UTF_8)
        val digest = UpdateProtocol.sha(raw)
        require(digest == record.getString("hash"))
        val fp = UpdateProtocol.fingerprint(repo.getString("publicKey"))
        require(fp == repo.getString("fingerprint"))
        val cacheKey = "$fp/$digest/${record.getString("signature")}"
        val policy = cache[cacheKey] ?: run {
            UpdateProtocol.verify(raw, record.getString("signature"), repo.getString("publicKey"))
            CommonNetworkPolicy.parse(raw).also {
                if (cache.size >= 32) cache.clear()
                cache[cacheKey] = it
            }
        }
        require(policy.revision == record.getLong("revision"))
        return policy
    }
    fun validate(repo: JSONObject, module: UpdateProtocol.Module) {
        if (module.unified) require(policy(repo).revision >= module.minPolicy) { "Eklenti için ortak CDN listesini güncelleyin" }
    }
    fun register(state: JSONObject, modules: Collection<UpdateProtocol.Module>) {
        if (modules.none { it.unified && it.type != "iptv" }&&!state.optBoolean("activePluginGenerations")) { NetworkPermissionGate.checker = null; return }
        val repos = state.getJSONObject("repositories")
        // All trusted stored policies form the same permission pool for every plugin.
        val policies = repos.keys().asSequence().map { repos.getJSONObject(it) }
            .filter { repo ->
                repo.has("networkPolicy") && repo.optBoolean("iptvRepository").not()
            }.map(::policy).toList()
        require(policies.isNotEmpty())
        NetworkPermissionGate.checker = { address, purpose ->
            val use = runCatching { CommonNetworkPolicy.Use.valueOf(purpose.uppercase(Locale.ROOT)) }.getOrNull()
            val permitted=when(purpose){
                "plugin" -> policies.any{it.allowsAny(address,pluginUses)}
                "playback" -> policies.any{it.allowsAny(address,playbackUses)}
                else -> use != null && policies.any { it.allows(address, use) }
            }
            // Most segment requests hit the cached shared rule; only a user-changed
            // site needs the live native Site Management fallback.
            permitted||run {
                val url=address.toHttpUrlOrNull()
                (use!=null||purpose=="plugin"||purpose=="playback")&&url!=null&&url.scheme=="https"&&url.port==443&&
                    url.username.isEmpty()&&url.password.isEmpty()&&url.fragment==null&&
                    Sites.all.any{url.host in SiteAddresses.hosts(it)}
            }
        }
    }

    fun iptvPolicy(state:JSONObject, repository:String)=livePolicy(state,repository,UpdateProtocol.IPTV_SCHEMA)
    fun siteLivePolicy(state:JSONObject, repository:String)=livePolicy(state,repository,UpdateProtocol.STANDALONE_SDK)
    private fun livePolicy(state:JSONObject, repository:String,schema:Int):CommonNetworkPolicy {
        val repo=state.getJSONObject("repositories").getJSONObject(repository)
        require(repo.optBoolean("enabled",true))
        val raw=repo.getString("index").toByteArray()
        UpdateProtocol.verify(raw,repo.getString("signature"),repo.getString("publicKey"))
        val index=UpdateProtocol.index(raw)
        require(index.schema==schema)
        val descriptor=requireNotNull(index.policy)
        require(repo.getJSONObject("networkPolicy").getString("hash")==descriptor.hash)
        val network = policy(repo)
        return if (index.publicLiveMedia) network.withPublicLiveMedia() else network
    }
}
