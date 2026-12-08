package app.filmmerkezi.tv.core

import android.util.AtomicFile
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Bounded catalog metadata. Search text and playback data stay outside this cache. */
class CatalogSnapshots(private val directory:File,private val legacyDirectory:File=directory,private val now:()->Long={System.currentTimeMillis()}) {
    @Volatile internal var generation=0L
        private set
    private val lock=Any()

    private fun file(key:String)=AtomicFile(File(legacyDirectory,"$key.json"))
    private fun files()=legacyDirectory.listFiles{_,name->name.endsWith(".json")}.orEmpty()
    internal data class SavedProvider(val page:CatalogPage,val fresh:Boolean,val savedAt:Long)
    private val providers get()=File(directory,"providers")
    private fun providerFile(key:String)=AtomicFile(File(providers,"$key.json"))
    private val pauses get()=AtomicFile(File(directory,"availability.state"))
    private fun readPauses()=runCatching{
        require(pauses.baseFile.length() in 1..8192L)
        pauses.openRead().bufferedReader(Charsets.UTF_8).use{JSONObject(it.readText())}
    }.getOrElse{JSONObject()}

    internal suspend fun readPauses(ids:Map<String,String>):Map<String,Long> = withContext(Dispatchers.IO){
        synchronized(lock){val data=readPauses();ids.mapValues{data.optLong(it.value)}.filterValues{it>now()}}
    }

    internal suspend fun savePause(key:String,until:Long)=withContext(Dispatchers.IO){
        synchronized(lock){
            val data=readPauses()
            data.keys().asSequence().filter{data.optLong(it)<=now()}.toList().forEach(data::remove)
            if(until>now())data.put(key,until)else if(data.remove(key)==null)return@synchronized
            runCatching {
                if(!directory.isDirectory&&!directory.mkdirs())throw IOException("Catalog cache directory unavailable")
                val out=pauses.startWrite()
                try{out.write(data.toString().toByteArray(Charsets.UTF_8));pauses.finishWrite(out)}
                catch(e:IOException){pauses.failWrite(out);throw e}
            }
        }
        Unit
    }

    internal suspend fun readProviders(keys:Map<String,String>):Map<String,SavedProvider> = withContext(Dispatchers.IO){
        synchronized(lock){keys.mapNotNull{(id,key)->
            runCatching {
                val file=providerFile(key)
                require(file.baseFile.length() in 1..PROVIDER_BYTES.toLong())
                val doc=file.openRead().bufferedReader(Charsets.UTF_8).use{JSONObject(it.readText())}
                val age=now()-doc.getLong("savedAt")
                require(doc.getInt("version")==1&&age in 0..PROVIDER_AGE&&doc.getString("site")==id)
                val value=PluginWire.page(doc.getJSONObject("page"))
                require(value.cards.size<=PROVIDER_CARDS&&value.cards.all{it.ref.siteId==id&&it.seriesRef?.siteId?.let{site->site==id}!=false})
                require(value.next?.siteId?.let{it==id}!=false&&value.coverage?.siteId?.let{it==id}!=false)
                id to SavedProvider(value,CatalogCachePolicy.fresh(doc.getLong("savedAt"),now()),doc.getLong("savedAt"))
            }.getOrNull()
        }.toMap()}
    }

    internal suspend fun writeProvider(key:String,site:String,page:CatalogPage,expectedGeneration:Long)=withContext(Dispatchers.IO){
        synchronized(lock){
            if(generation!=expectedGeneration)return@synchronized
            // Keep the whole parsed first page up to the byte limit so the cursor never skips cached cards.
            if(page.cards.size>PROVIDER_CARDS)return@synchronized
            val raw=JSONObject().put("version",1).put("savedAt",now()).put("site",site)
                .put("page",PluginWire.page(page)).toString().toByteArray(Charsets.UTF_8)
            if(raw.size>PROVIDER_BYTES)return@synchronized
            runCatching {
                if(!providers.isDirectory&&!providers.mkdirs())throw IOException("Catalog provider cache unavailable")
                val file=providerFile(key);val out=file.startWrite()
                try{out.write(raw);file.finishWrite(out)}catch(e:IOException){file.failWrite(out);throw e}
                val ordered=providers.listFiles{_,name->name.endsWith(".json")}.orEmpty().sortedByDescending(File::lastModified)
                var size=0L
                ordered.forEachIndexed{i,entry->size+=entry.length();if(i>=PROVIDER_FILES||size>PROVIDER_TOTAL)AtomicFile(entry).delete()}
            }
        }
        Unit
    }

    internal suspend fun read(key:String,sites:Set<String>):List<UnifiedItem> = withContext(Dispatchers.IO){
        synchronized(lock){
            runCatching {
                val file=file(key)
                val raw=file.openRead().use{input->
                    require(file.baseFile.length() in 1..MAX_BYTES.toLong())
                    input.readBytes()
                }
                require(raw.size in 1..MAX_BYTES)
                val doc=JSONObject(raw.toString(Charsets.UTF_8))
                require(doc.getInt("version")==1&&now()-doc.getLong("savedAt") in 0..MAX_AGE)
                val items=doc.getJSONArray("items")
                require(items.length()<=MAX_ITEMS)
                (0 until items.length()).map{index->
                    val item=items.getJSONObject(index)
                    fun card(o:JSONObject):Card {
                        require(o.getJSONObject("ref").getString("siteId") in sites)
                        require(o.optJSONObject("seriesRef")?.getString("siteId")?.let{it in sites}!=false)
                        return Contracts.readCard(o)
                    }
                    val variants=item.getJSONArray("alternatives")
                    require(variants.length() in 1..MAX_ALTERNATIVES)
                    UnifiedItem(item.getString("identity"),card(item.getJSONObject("card")),(0 until variants.length()).map{card(variants.getJSONObject(it))})
                }
            }.getOrDefault(emptyList())
        }
    }

    internal suspend fun bytes():Long=withContext(Dispatchers.IO){synchronized(lock){
        files().sumOf(File::length)+providers.listFiles().orEmpty().sumOf(File::length)+pauses.baseFile.length()
    }}
    internal suspend fun clear()=withContext(Dispatchers.IO){synchronized(lock){
        generation++
        files().forEach{AtomicFile(it).delete()}
        providers.listFiles{_,name->name.endsWith(".json")}.orEmpty().forEach{AtomicFile(it).delete()}
        pauses.delete()
    }}

    companion object {
        private const val MAX_BYTES=384*1024
        private const val MAX_ITEMS=120
        private const val MAX_ALTERNATIVES=16
        private const val MAX_AGE=24*60*60*1000L
        private const val PROVIDER_CARDS=120
        private const val PROVIDER_BYTES=128*1024
        private const val PROVIDER_FILES=144
        private const val PROVIDER_TOTAL=8*1024*1024L
        private const val PROVIDER_AGE=7*24*60*60*1000L
    }
}
