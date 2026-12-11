package app.filmmerkezi.tv.updates

import app.filmmerkezi.tv.pluginapi.Plugin

/** Shares the public ABI and Android/Java platform classes with a standalone DEX. */
internal class PluginApiParent : ClassLoader(Plugin::class.java.classLoader?.parent) {
    override fun loadClass(name: String, resolve: Boolean): Class<*> {
        if (name.startsWith("app.filmmerkezi.tv.pluginapi.")) {
            return Plugin::class.java.classLoader!!.loadClass(name)
        }
        return super.loadClass(name, resolve)
    }
}
