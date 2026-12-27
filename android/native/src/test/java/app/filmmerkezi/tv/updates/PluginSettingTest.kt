package app.filmmerkezi.tv.updates

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class PluginSettingTest {
    @Test fun signedSchemaDeclaresSettingsWithoutNativeSiteCode() {
        val fields=PluginSetting.parse(JSONArray("""[
            {"key":"turkish","label":"Türkçe tercih et","type":"toggle","default":true},
            {"key":"mode","label":"Kaynak tercihi","type":"choice","choices":[{"value":"auto","label":"Otomatik"},{"value":"manual","label":"Elle"}]},
            {"key":"account","label":"Hesap","type":"text","maxLength":20,"secret":true} ]"""))
        assertTrue(fields[0].accepts(false));assertFalse(fields[0].accepts("false"))
        assertEquals("auto",fields[1].default);assertFalse(fields[1].accepts("missing"))
        assertTrue(fields[2].secret);assertFalse(fields[2].accepts("x".repeat(21)))
    }
    @Test fun duplicateKeysOrInvalidDefaultsAreRejected() {
        for(raw in listOf(
            """[{"key":"mode","label":"Mode","type":"toggle","default":"true"}]""",
            """[{"key":"mode","label":"Mode","type":"toggle"},{"key":"mode","label":"Duplicate","type":"text"}]""",
            """[{"key":"mode","label":"Mode","type":"choice","choices":[]}]"""
        ))assertThrows(Exception::class.java){PluginSetting.parse(JSONArray(raw))}
    }
}
