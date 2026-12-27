package app.filmmerkezi.tv.updates

import org.json.JSONObject

/** Signed extension declarations, independent of site IDs and APK version codes. */
internal data class PluginServiceContract(
    val required: Map<String, Int> = emptyMap(),
    val optional: Map<String, Int> = emptyMap(),
    val operations: Map<String, Long> = emptyMap(),
    val settings:List<PluginSetting> = emptyList(),
    val catalogSections:Set<String> = emptySet(),
) {
    fun requireSupported(services: Map<String, Int>) {
        val missing = required.filter { (name, version) -> (services[name] ?: 0) < version }
        require(missing.isEmpty()) {
            "Eklentinin gerekli hizmetleri desteklenmiyor: " +
                missing.entries.joinToString { "${it.key} v${it.value}" }
        }
    }

    companion object {
        val hostServices = mapOf("network" to 1, "storage" to 1, "components" to 1, "cancellation" to 1, "browser" to 1, "assets" to 1, "preferences" to 1,"media" to 1)
        private val identifier = Regex("[a-z][A-Za-z0-9_.-]{0,79}")
        fun capabilities() = JSONObject().put("version", 1).put("services", JSONObject(hostServices))

        fun parse(value: JSONObject?): PluginServiceContract {
            if (value == null) return PluginServiceContract()
            require(value.get("version") is Int && value.getInt("version") == 1) {
                "Eklenti hizmet sözleşmesi sürümü desteklenmiyor"
            }
            fun versions(key: String): Map<String, Int> {
                if (!value.has(key)) return emptyMap()
                val entries = value.getJSONObject(key)
                require(entries.length() <= 32)
                return entries.keys().asSequence().associateWith { name ->
                    require(identifier.matches(name))
                    val version = entries.get(name)
                    require(version is Int && version in 1..1000) { "Hizmet sürümü geçersiz: $name" }
                    version
                }
            }
            val required = versions("requires")
            val optional = versions("optional")
            require(required.keys.intersect(optional.keys).isEmpty()) { "Hizmet iki kez bildirildi" }
            val operations = if (!value.has("operations")) emptyMap() else {
                val entries = value.getJSONObject("operations")
                require(entries.length() <= 64)
                entries.keys().asSequence().associateWith { name ->
                    require(identifier.matches(name)) { "Eklenti işlem adı geçersiz" }
                    val timeout = entries.get(name)
                    require(timeout is Number && timeout.toDouble() == timeout.toLong().toDouble() &&
                        timeout.toLong() in 1000L..120000L) { "Eklenti işlem süresi geçersiz" }
                    timeout.toLong()
                }
            }
            val settings=if(value.has("settings"))PluginSetting.parse(value.getJSONArray("settings"))else emptyList()
            val sections=if(value.has("catalogSections")) {
                val array=value.getJSONArray("catalogSections");require(array.length()<=32)
                List(array.length()){array.getString(it).also{name->require(name.matches(Regex("[A-Z][A-Z0-9_]{0,63}")))}}.toSet()
            } else emptySet()
            require(sections.isEmpty()||"catalog.section" in operations) { "Katalog hizmeti işlemi bildirilmemiş" }
            return PluginServiceContract(required, optional, operations,settings,sections)
        }
    }
}
