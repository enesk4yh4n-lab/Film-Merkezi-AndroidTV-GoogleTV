package app.filmmerkezi.tv.updates

internal object PluginOperationPolicy {
    private val siteOperations = setOf("search", "browse", "detail", "episodes", "options", "filtered", "parseList", "collections", "trim")
    fun accepts(module: UpdateProtocol.Module, operation: String): Boolean {
        if (module.type == "iptv") return false
        if (operation == "liveCatalog" || operation == "liveResolve")
            return module.standalone && module.type == "site" && module.site?.optBoolean("liveCatalog") == true
        if (module.standalone && operation in module.serviceContract.operations) return true
        if (operation == "describe") return true
        if (operation == "resolve") return module.unified || module.type == "resolver"
        if (module.type != "site") return false
        if (operation in setOf("iptvResolve", "sessionStatus", "sessionClose")) return module.standalone
        return operation in siteOperations
    }
}
