package app.filmmerkezi.tv.updates

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64

class PackageAvailabilityTest {
    private val pair=KeyPairGenerator.getInstance("RSA").apply{initialize(2048)}.generateKeyPair()
    private fun key(pair:KeyPair)=Base64.getEncoder().encodeToString(pair.public.encoded)
    private fun repo(states:JSONArray,pair:KeyPair=this.pair):JSONObject {
        val public=key(pair)
        val raw=JSONObject().put("schemaVersion",1).put("platform","android").put("runtime","kotlin-dex-v1")
            .put("id","qa").put("name","QA").put("publicKey",public).put("revision",2).put("packages",JSONArray()).put("packageStates",states).toString().toByteArray()
        val signature=Base64.getEncoder().encodeToString(Signature.getInstance("SHA256withRSA").run{initSign(pair.private);update(raw);sign()})
        return JSONObject().put("publicKey",public).put("fingerprint",UpdateProtocol.fingerprint(public))
            .put("index",raw.toString(Charsets.UTF_8)).put("signature",signature)
    }
    private fun module(id:String="p002",dependencies:List<UpdateProtocol.Dependency> = emptyList())=UpdateProtocol.Module(id,"3.0.0","site",id,1,23,"entry",
        JSONObject().put("id",id).put("name",id).put("base","https://example.com"),dependencies,emptyList(),"plugin.jar","a".repeat(64),1)
    @Test fun explicitSignedWithdrawalStopsActivationButDoesNotDeleteUserRecordsOrPackage() {
        val r=repo(JSONArray("""[{"id":"p002","state":"withdrawn","reason":"Destek sona erdi"}]"""))
        val identity=r.getString("fingerprint")+"/p002"
        val record=JSONObject().put("repo","qa").put("enabled",true)
        val state=JSONObject().put("repositories",JSONObject().put("qa",r)).put("packages",JSONObject().put(identity,record))
            .put("library",JSONObject().put("progress",12345).put("myList",true))
        val before=state.toString();val m=module()
        assertTrue(PackageAvailability.blocked(state,identity,m))
        assertTrue(PackageSets.activeSites(state,mapOf(identity to m)).isEmpty())
        assertEquals(before,state.toString())
        assertTrue(state.getJSONObject("packages").getJSONObject(identity).getBoolean("enabled"))
    }
    @Test fun MissingPackageOrNoIndexDoesNotAutomaticallyWithdraw() {
        val r=repo(JSONArray());assertTrue(PackageAvailability.decisions(r).isEmpty())
        assertTrue(PackageAvailability.decisions(JSONObject()).isEmpty())
    }
    @Test fun FixedVersionCanBeAllowedWhileOldVersionRemainsBlocked() {
        val decision=PackageAvailability.parse(JSONArray("""[{"id":"p002","state":"withdrawn","beforeVersion":"3.0.2"}]""")).getValue("p002")
        assertTrue(decision.blocks("3.0.1"));assertFalse(decision.blocks("3.0.2"));assertFalse(decision.blocks("3.1.0"))
    }
    @Test fun ReinstatementMustBeExplicitAndCannotLoseTheOldDecisionSilently() {
        val previous=PackageAvailability.parse(JSONArray("""[{"id":"p002","state":"withdrawn"}]"""))
        assertThrows(IllegalArgumentException::class.java){PackageAvailability.requireContinuity(previous,emptyMap())}
        val next=PackageAvailability.parse(JSONArray("""[{"id":"p002","state":"available"}]"""))
        PackageAvailability.requireContinuity(previous,next);assertFalse(next.getValue("p002").blocks("3.0.0"))
    }
    @Test fun InvalidOrDuplicateDecisionsAreRejected() {
        for(raw in listOf("""[{"id":"p002","state":"broken"}]""",
            """[{"id":"p002","state":"available","beforeVersion":"3.0.2"}]""",
            """[{"id":"p002","state":"available"},{"id":"p002","state":"withdrawn"}]"""))
            assertThrows(Exception::class.java){PackageAvailability.parse(JSONArray(raw))}
    }
    @Test fun ChangedSignedDecisionIsNotTrusted() {
        val r=repo(JSONArray("""[{"id":"p002","state":"withdrawn"}]"""))
        r.put("index",r.getString("index").replace("withdrawn","available"))
        assertThrows(Exception::class.java){PackageAvailability.decisions(r)}
    }
    @Test fun WithdrawalOfAComponentAlsoStopsDependentProviders() {
        val r=repo(JSONArray("""[{"id":"component-example","state":"withdrawn"}]"""))
        val fp=r.getString("fingerprint");val site=module(dependencies=listOf(UpdateProtocol.Dependency(fp,"component-example","3.0.0","4.0.0")))
        val dependency=module("component-example").copy(type="resolver",site=null)
        val packages=JSONObject().put("$fp/p002",JSONObject().put("repo","qa")).put("$fp/component-example",JSONObject().put("repo","qa"))
        val state=JSONObject().put("repositories",JSONObject().put("qa",r)).put("packages",packages)
        assertTrue(PackageSets.activeSites(state,mapOf("$fp/p002" to site,"$fp/component-example" to dependency)).isEmpty())
        val modules=mapOf("$fp/p002" to site,"$fp/component-example" to dependency)
        val notices=WithdrawalNotices.pending(state,emptySet(),modules)
        assertEquals(listOf("p002"),notices.map{it.id})
        assertTrue(WithdrawalNotices.pending(state,notices.map{it.token}.toSet(),modules).isEmpty())
        assertTrue(WithdrawalNotices.pending(state,emptySet(),modules.mapValues{(_,m)->m.copy(version="3.0.1")}).single().token!=notices.single().token)
        packages.getJSONObject("$fp/p002").put("enabled",false)
        assertTrue(WithdrawalNotices.pending(state,emptySet(),modules).isEmpty())
    }

    @Test fun NoWithdrawalNoticeForUnlistedOrReinstatedPackage() {
        for(decision in listOf("[]","""[{"id":"p002","state":"available"}]""")) {
            val r=repo(JSONArray(decision));val identity=r.getString("fingerprint")+"/p002"
            val state=JSONObject().put("repositories",JSONObject().put("qa",r))
                .put("packages",JSONObject().put(identity,JSONObject().put("repo","qa")))
            assertTrue(WithdrawalNotices.pending(state,emptySet(),mapOf(identity to module())).isEmpty())
        }
    }
}
