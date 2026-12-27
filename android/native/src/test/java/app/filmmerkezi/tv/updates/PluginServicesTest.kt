package app.filmmerkezi.tv.updates

import app.filmmerkezi.tv.pluginapi.PluginHost
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PluginServicesTest {
    private fun manifest() = JSONObject("""{"schemaVersion":3,"platform":"android","runtime":"kotlin-dex-v3","sdkMin":3,"sdkMax":4,
      "id":"p002","type":"site","version":"3.0.0","name":"P002","minAppVersionCode":58,"minSdk":23,
      "entryClass":"app.filmmerkezi.addon.TestEntry","minNetworkPolicyRevision":1,"dependencies":[],
      "site":{"id":"p002","name":"P002","base":"https://site.example.com"},
      "artifact":{"path":"packages/p002/3.0.0/plugin.jar","size":100,"sha256":"${"a".repeat(64)}"}}""")

    @Test fun signedManifestControlsCustomWorkerOperationsAndCopiesKeepTheContract() {
        val raw = manifest().put("extensionApi", JSONObject("""{"version":1,"requires":{"network":1},"operations":{"suggest":7000,"new.refresh":9000}}"""))
        val module=UpdateProtocol.module(raw.toString().toByteArray())
        assertTrue(PluginOperationPolicy.accepts(module,"suggest"))
        assertTrue(PluginOperationPolicy.accepts(module.copy(minPolicy=2),"new.refresh"))
        assertFalse(PluginOperationPolicy.accepts(module,"unregistered.execute"))
        assertFalse(PluginOperationPolicy.accepts(module,"liveResolve"))
        val legacy=UpdateProtocol.module(manifest().toString().toByteArray())
        assertTrue(PluginOperationPolicy.accepts(legacy,"search"))
        assertFalse(PluginOperationPolicy.accepts(legacy,"suggest"))
    }

    @Test fun componentExportsAreExplicitAndMissingHostServicesFailDuringManifestParsing() {
        val raw=manifest().put("id","component-fixture").put("type","resolver")
        raw.remove("site")
        raw.getJSONObject("artifact").put("path","packages/component-fixture/3.0.0/plugin.jar")
        raw.put("extensionApi",JSONObject("""{"version":1,"operations":{"session.refresh":8000}}"""))
        val component=UpdateProtocol.module(raw.toString().toByteArray())
        assertTrue(PluginOperationPolicy.accepts(component,"session.refresh"))
        assertTrue(PluginOperationPolicy.accepts(component,"resolve"))
        assertFalse(PluginOperationPolicy.accepts(component,"search"))
        raw.put("extensionApi",JSONObject("""{"version":1,"requires":{"future.browser":2}}"""))
        assertThrows(IllegalArgumentException::class.java) { UpdateProtocol.module(raw.toString().toByteArray()) }
    }

    @Test fun legacyManifestNeedsNoServicesAndOptionalFutureServiceDoesNotBlock() {
        PluginServiceContract.parse(null).requireSupported(emptyMap())
        val optional = PluginServiceContract.parse(JSONObject("""{"version":1,"optional":{"future.browser":2}}"""))
        optional.requireSupported(PluginServiceContract.hostServices)
        assertEquals(2, optional.optional["future.browser"])
    }

    @Test fun requiredCapabilityMustActuallyExistAtTheRequestedVersion() {
        val contract = PluginServiceContract.parse(JSONObject("""{"version":1,"requires":{"browser":2}}"""))
        val error = assertThrows(IllegalArgumentException::class.java) { contract.requireSupported(mapOf("browser" to 1)) }
        assertTrue(error.message!!.contains("browser v2"))
        contract.requireSupported(mapOf("browser" to 2))
    }

    @Test fun pluginCanDeclareNewOperationsWithoutAnApkOperationListChange() {
        val contract = PluginServiceContract.parse(JSONObject("""{"version":1,"operations":{"suggest":7000,"newProvider.refreshSession":45000}}"""))
        assertEquals(7000L, contract.operations["suggest"])
        assertEquals(45000L, contract.operations["newProvider.refreshSession"])
    }

    @Test fun malformedContractsAndUnboundedBudgetsAreRejected() {
        for (raw in listOf(
            """{"version":2}""", """{"version":"1"}""",
            """{"version":1,"requires":{"network":true}}""",
            """{"version":1,"requires":{"network":1},"optional":{"network":1}}""",
            """{"version":1,"operations":{"../execute":1000}}""",
            """{"version":1,"operations":{"slow":120001}}""",
            """{"version":1,"operations":{"fast":1.5}}"""
        )) assertThrows(Exception::class.java) { PluginServiceContract.parse(JSONObject(raw)) }
    }

    private class Host : PluginHost {
        var last = ""
        override fun cancelled() = true
        override fun request(payload: String): String { last = payload; return "{\"body\":\"fixture\"}" }
        override fun resolver(dependencyId: String, operation: String, payload: String): String {
            last = "$dependencyId:$operation:${JSONObject(payload).getInt("id")}"
            return "{\"result\":true}"
        }
        override fun storage(operation: String, key: String, value: String): String {
            last = "$operation:$key:$value"; return "stored"
        }
    }

    @Test fun servicesPreservePayloadAndUseExistingHostGates() {
        val host = Host(); val bridge = PluginHostServices(host)
        val request = "{\"url\":\"https://fixture.example/api\",\"method\":\"POST\",\"body\":\"data\"}"
        assertEquals("fixture", JSONObject(bridge.call("network",1,"request",request)).getString("body"))
        assertEquals(request, host.last)
        bridge.call("components",1,"call","""{"id":"component-fixture","operation":"new.refresh","payload":{"id":7}}""")
        assertEquals("component-fixture:new.refresh:7", host.last)
        assertEquals("stored",JSONObject(bridge.call("storage",1,"put","""{"key":"language","value":"tr"}""")).getString("value"))
        assertEquals("put:language:tr", host.last)
        assertTrue(JSONObject(bridge.call("cancellation",1,"status","{}")).getBoolean("cancelled"))
    }

    @Test fun unsupportedCallsNeverReachTheHost() {
        val host=Host(); val bridge=PluginHostServices(host)
        for (call in listOf(Triple("network",2,"request"), Triple("network",1,"execute"),
            Triple("storage",1,"clearEverything"), Triple("native-code",1,"load"))) {
            assertThrows(Exception::class.java) { bridge.call(call.first,call.second,call.third,"{}") }
            assertEquals("",host.last)
        }
    }
    @Test fun mediaCapabilitiesDescribeGenericTransportRatherThanProviderIds() {
        val host=Host()
        val result=JSONObject(PluginHostServices(host).call("media",1,"capabilities","{}"))
        assertEquals(1,result.getInt("requestRenewal"))
        assertTrue(result.getBoolean("sequentialParts"))
        assertTrue(result.getJSONArray("transportRequirements").toString().contains("http1-api-max-{api}"))
        assertEquals("",host.last)
    }
}
