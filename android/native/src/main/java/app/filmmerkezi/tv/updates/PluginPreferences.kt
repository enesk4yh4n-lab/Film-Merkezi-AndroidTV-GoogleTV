package app.filmmerkezi.tv.updates

import android.content.Context
import android.util.AtomicFile
import java.io.File
import org.json.JSONObject

/** Disk reads on every call avoid stale SharedPreferences caches across app/plugin processes. */
internal class PluginPreferences(context:Context,identity:String,private val settings:List<PluginSetting>) {
    private val root=File(context.filesDir,"plugin-preferences").apply{mkdirs()}
    private val name=UpdateProtocol.sha(identity.toByteArray(Charsets.UTF_8))
    private val file=AtomicFile(File(root,"$name.json"))
    companion object { private val guard=Any() }
    private fun <T> locked(block:()->T):T=synchronized(guard) {
        java.io.RandomAccessFile(File(root,"$name.lock"),"rw").use{handle->handle.channel.lock().use{block()}}
    }
    private fun read():JSONObject=if(file.baseFile.exists())file.openRead().use { input->
        require(input.available()<=128*1024)
        JSONObject(input.readBytes().toString(Charsets.UTF_8))
    } else JSONObject()
    fun values():JSONObject=locked {
        val saved=read()
        JSONObject().also{out->settings.forEach{field->val value=saved.opt(field.key)
            out.put(field.key,if(value!=null&&field.accepts(value))value else field.default)}}
    }
    fun set(key:String,value:Any)=locked {
        val setting=settings.singleOrNull{it.key==key}?:error("Eklenti ayarı bildirilmemiş")
        require(setting.accepts(value)) { "Eklenti ayarı değeri geçersiz" }
        val next=read().put(key,value);val bytes=next.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size<=128*1024)
        val output=file.startWrite()
        try{output.write(bytes);file.finishWrite(output)}catch(e:Throwable){file.failWrite(output);throw e}
    }
    fun call(method:String,payload:String):String {
        val args=JSONObject(payload)
        return when(method) {
            "get" -> JSONObject().put("values",values()).toString()
            "set" -> {set(args.getString("key"),args.get("value"));JSONObject().put("values",values()).toString()}
            else -> error("Eklenti tercih işlemi desteklenmiyor")
        }
    }
}
