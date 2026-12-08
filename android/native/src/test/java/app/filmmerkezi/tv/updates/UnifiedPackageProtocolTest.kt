package app.filmmerkezi.tv.updates

import app.filmmerkezi.tv.NetworkPermissionGate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64

class UnifiedPackageProtocolTest {
    private val pair=KeyPairGenerator.getInstance("RSA").apply{initialize(2048)}.generateKeyPair()
    private fun signature(raw:ByteArray)=Base64.getEncoder().encodeToString(Signature.getInstance("SHA256withRSA").run{initSign(pair.private);update(raw);sign()})
    private fun manifest()=JSONObject("""{"schemaVersion":2,"platform":"android","runtime":"kotlin-dex-v2","sdkMin":2,"sdkMax":3,
      "id":"p002","type":"site","version":"0.0.1","name":"P002","minAppVersionCode":46,"minSdk":23,
      "entryClass":"app.filmmerkezi.addon.TestEntry","minNetworkPolicyRevision":1,"dependencies":[],
      "site":{"id":"p002","name":"P002","base":"https://site.example.com"},
      "artifact":{"path":"packages/p002/0.0.1/plugin.jar","size":100,"sha256":"${"a".repeat(64)}"}}""")
    private fun repo():JSONObject {
        val raw="""{"schemaVersion":1,"revision":1,"rules":[{"id":"shared","host":"example.com","match":"subdomains","uses":["site","media","image"]}]}""".toByteArray()
        val key=Base64.getEncoder().encodeToString(pair.public.encoded)
        return JSONObject().put("publicKey",key).put("fingerprint",UpdateProtocol.fingerprint(key)).put("networkPolicy",
            JSONObject().put("raw",String(raw)).put("signature",signature(raw)).put("hash",UpdateProtocol.sha(raw)).put("revision",1))
    }
    @Test fun singlePackageContainsResolveWithoutDependency() {
        val m=UpdateProtocol.module(manifest().toString().toByteArray())
        assertTrue(m.unified);assertTrue(m.dependencies.isEmpty());assertTrue(m.origins.isEmpty())
        CommonPolicyRuntime.validate(repo(),m)
        for(change in listOf<(JSONObject)->Unit>(
            {it.put("origins",JSONArray(listOf("https://example.com")))},
            {it.put("id","r002").put("type","resolver").remove("site")},
            {it.put("minNetworkPolicyRevision",0)}
        )){
            val invalid=manifest().also(change)
            assertThrows(Exception::class.java){UpdateProtocol.module(invalid.toString().toByteArray())}
        }
    }
    @Test fun policyMustBeVerifiedAndNewEnoughBeforeActivation() {
        val m=UpdateProtocol.module(manifest().toString().toByteArray())
        assertThrows(Exception::class.java){CommonPolicyRuntime.validate(JSONObject(),m)}
        val changed=repo().also{it.getJSONObject("networkPolicy").put("raw","{}")}
        assertThrows(Exception::class.java){CommonPolicyRuntime.validate(changed,m)}
        assertThrows(Exception::class.java){CommonPolicyRuntime.validate(repo(),m.copy(minPolicy=2))}
    }
    @Test fun allPluginsUseSamePolicyAndPurposeAndHostBoundariesRemain() {
        val module=UpdateProtocol.module(manifest().toString().toByteArray())
        val state=JSONObject().put("repositories",JSONObject().put("test",repo()))
        val before=NetworkPermissionGate.checker
        try {
            CommonPolicyRuntime.register(state,listOf(module))
            assertTrue(NetworkPermissionGate.allows("https://cdn.example.com/a","media"))
            assertTrue(NetworkPermissionGate.allows("https://other.example.com/a","plugin"))
            assertFalse(NetworkPermissionGate.allows("https://cdn.example.com/a","script"))
            assertFalse(NetworkPermissionGate.allows("https://cdn.example.com.evil.com/a","media"))
        } finally {NetworkPermissionGate.checker=before}
    }
    @Test fun nativeSiteAddressChangeDoesNotNeedAnExtraCdnPermission() {
        val module=UpdateProtocol.module(manifest().toString().toByteArray())
        val state=JSONObject().put("repositories",JSONObject().put("test",repo()))
        val before=NetworkPermissionGate.checker
        val sites=app.filmmerkezi.tv.core.Sites.all
        try {
            app.filmmerkezi.tv.core.Sites.installed(listOf(app.filmmerkezi.tv.core.SiteSpec(
                "p002","P002","https://changed.example.net","/?s=","/","a","h2")))
            CommonPolicyRuntime.register(state,listOf(module))
            assertTrue(NetworkPermissionGate.allows("https://changed.example.net/catalog","site"))
            assertTrue(NetworkPermissionGate.allows("https://changed.example.net/poster.jpg","image"))
            assertFalse(NetworkPermissionGate.allows("https://sub.changed.example.net/catalog","site"))
            assertFalse(NetworkPermissionGate.allows("https://changed.example.net.evil.com/catalog","site"))
        } finally {app.filmmerkezi.tv.core.Sites.installed(sites);NetworkPermissionGate.checker=before}
    }
}
