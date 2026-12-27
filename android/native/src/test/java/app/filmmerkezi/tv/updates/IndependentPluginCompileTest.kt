package app.filmmerkezi.tv.updates

import app.filmmerkezi.tv.pluginapi.Plugin
import app.filmmerkezi.tv.pluginapi.PluginHost
import app.filmmerkezi.tv.pluginapi.PluginServiceHost
import java.io.File
import java.net.URLClassLoader
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Compiles separately: APK classes are deliberately absent from javac's classpath. */
class IndependentPluginCompileTest {
    @Test fun newProviderAndComponentCompileAndExecuteWithoutNativeClasses() {
        val repository=generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
            .first { File(it,"android/pluginApi/examples").isDirectory }
        val sources=File(repository,"android/pluginApi/examples")
        val destination=Files.createTempDirectory("fm-independent-plugin-").toFile()
        try {
            val compiler=File(System.getProperty("java.home"),"bin/javac.exe")
            assertTrue("JVM sınır testi tam JDK gerektirir",compiler.isFile)
            val classpath=listOf(Plugin::class.java,JSONObject::class.java).map {
                File(it.protectionDomain.codeSource.location.toURI()).absolutePath
            }.distinct().joinToString(File.pathSeparator)
            val compilation=ProcessBuilder(compiler.path,"-encoding","UTF-8","-classpath",classpath,"-d",destination.path,
                File(sources,"IndependentProvider.java").path,File(sources,"IndependentComponent.java").path).redirectErrorStream(true).start()
            val diagnostics=compilation.inputStream.bufferedReader().readText()
            assertEquals(diagnostics,0,compilation.waitFor())
            val parent=object:ClassLoader(ClassLoader.getSystemClassLoader().parent) {
                override fun loadClass(name:String,resolve:Boolean):Class<*> {
                    if(name.startsWith("app.filmmerkezi.tv.pluginapi.")||name.startsWith("org.json."))
                        return Plugin::class.java.classLoader.loadClass(name)
                    return super.loadClass(name,resolve)
                }
            }
            URLClassLoader(arrayOf(destination.toURI().toURL()),parent).use { loader ->
                assertThrows(ClassNotFoundException::class.java) { loader.loadClass("app.filmmerkezi.tv.updates.UpdateProtocol") }
                val provider=loader.loadClass("app.filmmerkezi.addon.example.IndependentProvider").getDeclaredConstructor().newInstance() as Plugin
                val component=loader.loadClass("app.filmmerkezi.addon.example.IndependentComponent").getDeclaredConstructor().newInstance() as Plugin
                var requested=""
                lateinit var host:PluginServiceHost
                host=object:PluginServiceHost {
                    private val services=PluginHostServices(this)
                    override fun capabilities()=PluginServiceContract.capabilities().toString()
                    override fun service(service:String,version:Int,method:String,payload:String)=services.call(service,version,method,payload)
                    override fun cancelled()=false
                    override fun request(payload:String):String {
                        requested=JSONObject(payload).getString("url")
                        return JSONObject().put("code",200).put("body","""{"cards":[{"title":"  Fixture film  "}],"next":null}""").toString()
                    }
                    override fun resolver(dependencyId:String,operation:String,payload:String):String {
                        assertEquals("component-example",dependencyId)
                        assertEquals("catalog.decorate",operation)
                        return component.call(operation,payload,host)
                    }
                    override fun storage(operation:String,key:String,value:String):String=error("Not used")
                }
                val result=JSONObject(provider.call("suggest","""{"site":{"base":"https://fixture.example"},"query":"film adı"}""",host))
                assertTrue(requested.startsWith("https://fixture.example/catalog?q="))
                assertEquals("Fixture film",result.getJSONArray("cards").getJSONObject(0).getString("title"))
            }
        } finally { destination.deleteRecursively() }
    }
}
