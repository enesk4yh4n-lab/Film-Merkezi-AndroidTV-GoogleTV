package app.filmmerkezi.tv.updates

import java.io.File
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PluginGenerationStoreTest {
    private val pair=KeyPairGenerator.getInstance("RSA").apply{initialize(2048)}.generateKeyPair()
    private val publicKey=Base64.getEncoder().encodeToString(pair.public.encoded)
    private val fp=UpdateProtocol.fingerprint(publicKey)
    private val owner="$fp/p002"
    private fun sign(bytes:ByteArray)=Base64.getEncoder().encodeToString(Signature.getInstance("SHA256withRSA").run{initSign(pair.private);update(bytes);sign()})
    private fun state(root:File,version:String):JSONObject {
        val bytes="fixture-code-$version".toByteArray();val hash=UpdateProtocol.sha(bytes)
        File(root,"objects").mkdirs();File(root,"objects/$hash.jar").writeBytes(bytes)
        val manifest=JSONObject("""{"schemaVersion":3,"platform":"android","runtime":"kotlin-dex-v3","sdkMin":3,"sdkMax":4,
            "id":"p002","version":"$version","type":"site","name":"P002","entryClass":"app.filmmerkezi.addon.Entry",
            "minAppVersionCode":59,"minSdk":23,"minNetworkPolicyRevision":1,"dependencies":[],
            "site":{"id":"generation-fixture","name":"P002","base":"https://example.com"},
            "extensionApi":{"version":1,"operations":{"fixture.status":5000,"fixture.close":5000}},
            "artifact":{"path":"packages/p002/$version/plugin.jar","size":${bytes.size},"sha256":"$hash"}}""").toString().toByteArray()
        val repo=JSONObject().put("publicKey",publicKey).put("fingerprint",fp)
        val record=JSONObject().put("repo","qa").put("manifest",manifest.toString(Charsets.UTF_8)).put("signature",sign(manifest)).put("artifact",hash)
        return JSONObject().put("packages",JSONObject().put(owner,record)).put("repositories",JSONObject().put("qa",repo))
    }
    private fun session()=PluginSessionSpec.parse(JSONObject("""{"siteId":"generation-fixture","id":"session-1",
        "statusOperation":"fixture.status","closeOperation":"fixture.close"}"""))
    @Test fun currentAndPinnedVersionsRemainDifferentAndGarbageCollectionCannotRemovePinnedCode() {
        val root=Files.createTempDirectory("fm-generation-").toFile()
        try {
            val store=PluginGenerationStore(root,alive={it==123},pin={from,to->from.copyTo(to)})
            val first=store.create(state(root,"3.0.0"),owner,123)
            store.configure(first.token,session());store.claim(first.token,123)
            val oldHash=first.state.getJSONObject("packages").getJSONObject(owner).getString("artifact")
            val second=store.create(state(root,"3.0.1"),owner,123)
            assertNotEquals(first.token,second.token)
            assertTrue(File(root,"objects/$oldHash.jar").delete())
            assertEquals("fixture-code-3.0.0",File(store.load(first.token,123).objects,"$oldHash.jar").readText())
            val old=UpdateProtocol.module(first.state.getJSONObject("packages").getJSONObject(owner).getString("manifest").toByteArray())
            val new=UpdateProtocol.module(second.state.getJSONObject("packages").getJSONObject(owner).getString("manifest").toByteArray())
            assertEquals("3.0.0",old.version);assertEquals("3.0.1",new.version)
            assertTrue(store.pinnedEntries().any{it.contains("@3.0.0:")})
            assertEquals(setOf("fixture.status","fixture.close"),store.load(first.token,123).operations)
            assertThrows(Exception::class.java){store.load(first.token,456)}
            store.release(first.token,123)
            assertThrows(Exception::class.java){store.load(first.token,123)}
            store.release(second.token,123)
        } finally {root.deleteRecursively()}
    }
    @Test fun unclaimedSourcesExpireAndDeadClientReleasesClaimedArtifacts() {
        val root=Files.createTempDirectory("fm-generation-expiry-").toFile();var time=1000L;var alive=true
        try {
            val store=PluginGenerationStore(root,now={time},alive={alive},pin={from,to->from.copyTo(to)})
            val state=state(root,"3.0.0");val active=store.create(state,owner,123);store.claim(active.token,123)
            val unused=store.create(state,owner,123)
            time+=100000;store.reap()
            assertNotNull(store.load(active.token,123))
            assertThrows(Exception::class.java){store.load(unused.token,123)}
            alive=false;store.reap();assertFalse(File(root,"generations/${active.token}").exists())
        } finally {root.deleteRecursively()}
    }
    @Test fun withdrawingProviderPreventsNewLeaseButKeepsAnExistingSnapshotReadable() {
        val root=Files.createTempDirectory("fm-generation-withdrawn-").toFile()
        try {
            val store=PluginGenerationStore(root,alive={it==123},pin={from,to->from.copyTo(to)})
            val state=state(root,"3.0.0");val old=store.create(state,owner,123);store.configure(old.token,session());store.claim(old.token,123)
            val raw=JSONObject().put("schemaVersion",1).put("platform","android").put("runtime","kotlin-dex-v1")
                .put("id","qa").put("name","QA").put("publicKey",publicKey).put("revision",2).put("packages",JSONArray())
                .put("packageStates",JSONArray("""[{"id":"p002","state":"withdrawn"}]""")).toString().toByteArray()
            state.getJSONObject("repositories").getJSONObject("qa").put("index",raw.toString(Charsets.UTF_8)).put("signature",sign(raw))
            assertThrows(Exception::class.java){store.create(state,owner,123)}
            assertEquals(owner,store.load(old.token,123).owner)
            store.release(old.token,123)
        } finally {root.deleteRecursively()}
    }
}
