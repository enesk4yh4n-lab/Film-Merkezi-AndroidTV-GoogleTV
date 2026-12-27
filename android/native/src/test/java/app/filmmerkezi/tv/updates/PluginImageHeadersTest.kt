package app.filmmerkezi.tv.updates

import app.filmmerkezi.tv.core.PluginImageHeaders
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PluginImageHeadersTest {
    @Test fun newProviderCanDeclareImageCompatibilityWithoutAnApkIdRule() {
        val value=PluginImageHeaders.parse(JSONObject("""{"imageHeaders":{"User-Agent":"Provider/2","X-Image-Version":"2","Referer":"https://future.example/"}}"""))
        assertEquals("Provider/2",value["User-Agent"])
        assertEquals("2",value["X-Image-Version"])
        assertTrue(PluginImageHeaders.parse(JSONObject()).isEmpty())
    }
    @Test fun persistentSecretsInvalidTypesAndHeaderInjectionAreRejected() {
        for(raw in listOf("""{"Cookie":"a=b"}""","""{"Authorization":"secret"}""","""{"User-Agent":true}""",
            """{"User-Agent":"one","user-agent":"two"}""","""{"User-Agent":"line\r\nbreak"}"""))
            assertThrows(Exception::class.java){PluginImageHeaders.parse(JSONObject().put("imageHeaders",JSONObject(raw)))}
    }
}
