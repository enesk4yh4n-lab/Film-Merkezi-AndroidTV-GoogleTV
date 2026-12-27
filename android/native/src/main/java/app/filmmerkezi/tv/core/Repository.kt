package app.filmmerkezi.tv.core

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.channels.Channel
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.util.LinkedHashMap

interface SiteProvider {
    val site: SiteSpec
    suspend fun search(query:String,next:PageCursor?=null):CatalogPage
    suspend fun browse(kind:ContentKind=ContentKind.MOVIE,next:PageCursor?=null):CatalogPage
    suspend fun detail(card:Card):Detail
    suspend fun episodes(card:Card):List<Episode>
}

/** Provider failures are isolated; presentation follows the user's merge and filter settings. */
class CatalogRepository(private val network:WebTransport,private val works:WorkStore?=null,private val requestOptions:()->CatalogRequestOptions={CatalogRequestOptions()},private val metadataSites:()->Set<String> = {requestOptions().sites.toSet()},private val snapshots:CatalogSnapshots?=null,private val networkAvailable:()->Boolean={true},private val awaitProviderStartup:suspend ()->Unit={},private val catalogDiagnostics:((String)->Unit)?=null) {
    private val parsing=Dispatchers.Default.limitedParallelism(1)
    private var providerRevision=-1L
    private var providerSnapshot:Map<String,NativeSiteProvider> = emptyMap()
    val providers:Map<String,NativeSiteProvider> get()=synchronized(this){
        if(providerRevision!=Sites.revision){providerSnapshot=Sites.all.associate{it.id to NativeSiteProvider(it,network,parsing)};providerRevision=Sites.revision}
        providerSnapshot
    }
    private data class CachedPage(val storedAt:Long,val page:UnifiedPage,val validUntil:Long)
    private val cache=object:LinkedHashMap<String,CachedPage>(8,0.75f,true) {
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,CachedPage>?)=size>6
    }
    private val siteSlots=CatalogQueue()
    internal fun prioritizePlayback(active:Boolean)=siteSlots.prioritizePlayback(active)
    private val availability=CatalogAvailability()
    private val manualRetries=mutableSetOf<String>()
    fun pausedFor(id:String)=availability.remaining(id)
    fun retrySite(id:String){availability.reset(id);synchronized(manualRetries){manualRetries.add(id)};invalidatePages()}
    fun invalidatePages(){synchronized(cache){cache.clear();trimGeneration++}}

    suspend fun suggest(siteId:String,query:String):List<Card> = siteSlots.withSlot(siteId) {
        if(siteId !in requestOptions().sites||pausedFor(siteId)>0)return@withSlot emptyList()
        withTimeoutOrNull(8000){provider(siteId).suggest(query).filter{!requestOptions().hideAdult||!AdultContent.blocked(it)}.take(8)}.orEmpty()
    }
    private var trimGeneration=0L
    suspend fun search(query:String,cursors:Map<String,PageCursor> = emptyMap()):UnifiedPage = observeSearch(query,cursors).last()
    suspend fun browse(kind:ContentKind=ContentKind.MOVIE,cursors:Map<String,PageCursor> = emptyMap()):UnifiedPage = observeBrowse(kind,cursors).last()
    fun observeSearch(query:String,cursors:Map<String,PageCursor> = emptyMap(),siteId:String?=null):Flow<UnifiedPage> =
        unified("search:$siteId:$query:$cursors",cursors,siteId,query){p,c->p.search(query,c)}
    fun observeBrowse(kind:ContentKind=ContentKind.MOVIE,cursors:Map<String,PageCursor> = emptyMap(),siteId:String?=null):Flow<UnifiedPage> =
        unified("browse:$siteId:$kind:$cursors",cursors,siteId,persist=true,verifyDetails=false,eligible={Sites.get(it).supports(kind)}){p,c->p.browse(kind,c)}
    fun observeFiltered(q:CatalogQuery,cursors:Map<String,PageCursor> = emptyMap(),siteId:String?=null):Flow<UnifiedPage>{
        val budget=java.util.concurrent.atomic.AtomicInteger(12)
        return unified("filtered:$siteId:${q.signature}:$cursors",cursors,siteId,persist=true,verifyDetails=false,eligible={Sites.get(it).supports(q.kind)}){p,c->p.filtered(q,c,check={budget.getAndDecrement()>0})}
    }
    fun observeSection(section:CatalogSection,cursors:Map<String,PageCursor> = emptyMap(),siteId:String?=null):Flow<UnifiedPage> =
        unified("section:$section:$siteId:$cursors",cursors,siteId,eligible={Sites.serviceSection(it,section)||section.routes(it).isNotEmpty()},verifyDetails=false,persist=true){p,c->p.section(section,c)}
    private fun unified(key:String,cursors:Map<String,PageCursor>,siteId:String?,query:String?=null,
        eligible:(String)->Boolean={true},verifyDetails:Boolean=true,persist:Boolean=false,read:suspend(NativeSiteProvider,PageCursor?)->CatalogPage):Flow<UnifiedPage> = channelFlow {
        val options=requestOptions()
        val selected=options.sites.filter{(siteId==null||it==siteId)&&eligible(it)}.mapNotNull(providers::get)
        val cacheKey=key+":"+options.signature+":"+Sites.revision
        if(cursors.keys.any{id->selected.none{it.site.id==id}})throw DataFailure(FailureKind.PARSE,"Devam bağlantısı seçili siteye ait değil","pagination")
        val requested=selected.filter{cursors.isEmpty()||cursors.containsKey(it.site.id)}
        val force=currentCoroutineContext()[CatalogVisit]?.refresh==true||siteId!=null&&synchronized(manualRetries){manualRetries.remove(siteId)}
        val (generation,hit)=synchronized(cache){trimGeneration to cache[cacheKey]?.takeIf{!force&&System.currentTimeMillis()-it.storedAt in 0..59999&&System.currentTimeMillis()<it.validUntil}}
        if(hit!=null){
            currentCoroutineContext()[CatalogVisit]?.validUntil=hit.validUntil
            val cards=hit.page.items.flatMap{it.alternatives}
            val items=if(works==null)hit.page.items else catalogPosters(works.cachedCatalog(cards)?:works.refresh(cards),cards)
            send(hit.page.copy(items=CatalogPresentation.project(items,options,cards.map{it.ref.id}.toSet())));return@channelFlow
        }
        val eligibleIds=requested.map{it.site.id}.toSet()
        val stamps=requested.associate{p->p.site.id to (p.site.id+"="+p.site.base+"@"+Sites.catalogRevision(p.site.id))}
        val pauseKeys=stamps.mapValues{TextKey.hash(it.value)}
        snapshots?.readPauses(pauseKeys)?.forEach(availability::restore)
        val keys=if(snapshots!=null&&persist&&cursors.isEmpty())stamps.mapValues{(_,stamp)->
            TextKey.hash(key.replaceFirst(":$siteId:",":")+":$stamp")
        }else emptyMap()
        val diskGeneration=snapshots?.generation?:0L
        val rows=linkedMapOf<String,CatalogPage>();val failures=linkedMapOf<String,SiteFailure>();val lock=Mutex()
        val saved=snapshots?.readProviders(keys).orEmpty()
        val successfulAt=saved.mapValues{it.value.savedAt}.toMutableMap()
        val visit=currentCoroutineContext()[CatalogVisit]
        val completed=saved.filterValues{it.fresh&&!force}.keys.toMutableSet()
        val stale=(saved.keys-completed).toMutableSet()
        if(keys.isNotEmpty()&&saved.size<keys.size){
            val stamp=stamps.values.joinToString("|")
            val oldKey=app.filmmerkezi.tv.updates.UpdateProtocol.sha("$key:${options.signature}:$stamp".toByteArray(Charsets.UTF_8))
            snapshots?.read(oldKey,eligibleIds).orEmpty().flatMap{it.alternatives}.distinctBy{it.ref.id}
                .groupBy{it.ref.siteId}.filterKeys{it !in saved}.forEach{(id,cards)->rows[id]=CatalogPage(cards);stale.add(id)}
        }
        saved.forEach{(id,value)->rows[id]=value.page}
        val observed=mutableMapOf<String,Card>()
        var pageValidUntil=Long.MAX_VALUE
        suspend fun snapshot(reuse:Boolean=false)=withContext(parsing){
            val listing=rows.values.flatMap{it.cards}
            val merged=works?.let{
                val ordered=CatalogMerge.ordered(rows)
                val changed=ordered.filter{card->observed[card.ref.id]!=card}
                val stored=if(reuse)it.cachedCatalog(ordered)else {
                    val updated=if(changed.isNotEmpty())it.observe(changed)else emptyList()
                    val covered=updated.flatMap{group->group.alternatives.map{card->card.ref.id}}.toSet()
                    if(ordered.all{card->card.ref.id in covered}){
                        val order=ordered.mapIndexed{index,card->card.ref.id to index}.toMap()
                        updated.sortedBy{group->group.alternatives.minOf{card->order[card.ref.id]?:Int.MAX_VALUE}}
                    }else it.cachedCatalog(ordered)
                }
                val result=stored?:it.observe(ordered)
                ordered.forEach{card->observed[card.ref.id]=card}
                catalogPosters(result,listing)
            }?:CatalogMerge.pages(rows)
            val fresh=rows.filterKeys{it in completed&&it !in failures}
            val validUntil=successfulAt.values.minOrNull()?.plus(CatalogCachePolicy.FRESH_MS)?:Long.MAX_VALUE
            visit?.validUntil=if(failures.isEmpty())validUntil else minOf(
                validUntil.takeIf{it>System.currentTimeMillis()}?:Long.MAX_VALUE,System.currentTimeMillis()+30_000)
            pageValidUntil=visit?.validUntil?:validUntil
            UnifiedPage(CatalogPresentation.project(merged,options,listing.map{it.ref.id}.toSet()),
                fresh.mapNotNull{(id,row)->row.next?.let{id to it}}.toMap(),failures.values.toList(),
                fresh.mapValues{it.value.cards.size},completed.size,requested.size,fresh.values.mapNotNull{it.coverage},stale.any{rows[it]?.cards?.isNotEmpty()==true})
        }
        var latest=snapshot(reuse=true)
        send(latest)
        val pending=requested.filter{it.site.id !in completed}
        val coldBrowse=persist&&!force&&siteId==null&&cursors.isEmpty()&&latest.items.isEmpty()
        if(pending.isNotEmpty()&&!withContext(Dispatchers.IO){networkAvailable()}){
            val offline=pending.map{SiteFailure(it.site.id,FailureKind.NETWORK,"İnternet bağlantısı yok")}
            // The saved provider stamps may already be expired. Give this failed read
            // the same short retry window as other failures, rather than reopening it
            // on every screen visit while the device remains offline.
            val now=System.currentTimeMillis()
            visit?.validUntil=minOf(pageValidUntil.takeIf{it>now}?:Long.MAX_VALUE,now+30_000)
            send(latest.copy(failures=offline,completedSites=requested.size))
            return@channelFlow
        }
        // Pending activation is local to the app. Do not charge it to a provider's network deadline.
        if(pending.isNotEmpty())awaitProviderStartup()
        data class Update(val id:String,val page:CatalogPage?,val failure:SiteFailure?)
        val updates=Channel<Update>(Channel.UNLIMITED)
        launch {
            try{supervisorScope { pending.forEach { p -> launch {
                // Waiting for a slot is outside the per-site deadline.
                val id=p.site.id
                val (row,failure)=siteSlots.withSlot(id) {
                    val started=System.nanoTime()
                    var result:CatalogPage?=null;var error:SiteFailure?=null
                    val ticket=availability.request(id)
                    if(ticket==null)error=SiteFailure(p.site.id,FailureKind.ACCESS,"Site geçici olarak bekletiliyor")
                    else{
                        try { result=withTimeout(20000){read(p,cursors[p.site.id])} }
                        catch(e:CancellationException){if(e is TimeoutCancellationException)error=SiteFailure(p.site.id,FailureKind.TIMEOUT,"Site zaman aşımı")else throw e}
                        catch(e:Exception){error=SiteFailure(p.site.id,(e as? DataFailure)?.kind?:FailureKind.PARSE,e.message?:"Site hatası",(e as? DataFailure)?.httpCode)}
                        if(error==null||withContext(Dispatchers.IO){networkAvailable()})availability.result(ticket,error)
                    }
                    if(coldBrowse)catalogDiagnostics?.invoke("$id ${error?.kind?: "cards=${result?.cards?.size?:0}"} in ${(System.nanoTime()-started)/1_000_000} ms")
                    result to error
                }
                val pause=availability.pausedUntil(id)
                if(pause>0L||failure==null)snapshots?.savePause(pauseKeys.getValue(id),pause)
                if(row!=null&&row.coverage?.local?.contains("section")!=true)
                    keys[id]?.let{snapshots?.writeProvider(it,id,row,diskGeneration)}
                updates.send(Update(id,row,failure))
            }}}}finally{updates.close()}
        }
        fun apply(update:Update){
            val (id,row,failure)=update
            completed.add(id)
            row?.let{
                if(it.coverage?.local?.contains("section")==true&&id in stale){
                    rows[id]=it.copy(cards=(it.cards+rows[id]?.cards.orEmpty()).distinctBy{card->card.ref.id})
                }else{rows[id]=it;stale.remove(id);successfulAt[id]=System.currentTimeMillis()}
            }
            failure?.let{failures[id]=it}
        }
        for(update in updates){
            apply(update)
            if(latest.items.isNotEmpty()&&completed.size<requested.size)delay(120)
            while(true)apply(updates.tryReceive().getOrNull()?:break)
            latest=snapshot();send(latest)
        }
        if(verifyDetails&&works!=null&&options.merge){
            val attempted=mutableSetOf<String>();val eligible=rows.values.flatMap{it.cards}.map{it.ref.id}.toSet()
            withTimeoutOrNull(20000){supervisorScope{repeat(2){launch{
                while(isActive){
                    val c=lock.withLock{
                        if(attempted.size>=12)null else withContext(parsing){ContentIdentity.verificationCandidates(latest.items.flatMap{it.alternatives}.filter{it.ref.id in eligible},query,eligible.size)}
                            .firstOrNull{it.ref.id !in attempted}?.also{attempted.add(it.ref.id)}
                    }?:break
                    try{val checked=siteSlots.withSlot(c.ref.siteId){provider(c.ref.siteId).detail(c).card};lock.withLock{
                            val row=rows[c.ref.siteId]?:return@withLock
                            rows[c.ref.siteId]=row.copy(cards=row.cards.map{if(it.ref.id==c.ref.id)checked.copy(poster=it.poster.ifBlank{checked.poster}) else it});latest=snapshot();send(latest)
                    }}catch(e:CancellationException){throw e}catch(_:Exception){}
                }
            }}}}
        }
        if(latest.failures.isEmpty()&&latest.coverage.none{"section" in it.local})synchronized(cache){
            if(generation==trimGeneration)cache[cacheKey]=CachedPage(System.currentTimeMillis(),latest,pageValidUntil)
        }
    }
    private fun catalogPosters(items:List<UnifiedItem>,listing:List<Card>):List<UnifiedItem>{
        val posters=listing.filter{it.poster.isNotBlank()}.associate{it.ref.id to it.poster}
        fun apply(card:Card)=posters[card.ref.id]?.takeIf{it!=card.poster}?.let{card.copy(poster=it)}?:card
        return items.map{it.copy(card=apply(it.card),alternatives=it.alternatives.map(::apply))}
    }
    suspend fun collections():List<Card> {
        val result=mutableListOf<Card>()
        for(id in requestOptions().sites){val p=providers[id]?:continue
            try{result.addAll(p.collections())}catch(e:CancellationException){throw e}catch(_:Exception){}
        }
        return result.distinctBy{it.ref.id}
    }
    fun provider(id:String)=providers[id]?:throw DataFailure(FailureKind.UNSUPPORTED,"Site eklentisi kurulu değil: $id","plugin")
    suspend fun availableDetail(card:Card):Detail=DetailFallback.read(card,known={
        val key=card.workId.ifBlank{works?.sourceCard(card.ref)?.workId.orEmpty()}
        if(key.isBlank())emptyList()else works?.cached(key)?.alternatives.orEmpty()
    },allowed=metadataSites,load=::detail)
    suspend fun detail(card:Card):Detail {
        val d=provider(card.ref.siteId).detail(card);val group=works?.item(d.card)
        val normalized=group?.alternatives?.firstOrNull{it.ref.pageUrl==d.card.ref.pageUrl}?:d.card
        return d.copy(card=normalized.copy(workId=group?.identity?:card.workId,ref=normalized.ref.copy(kind=ContentIdentity.facts(normalized).kind)),episodes=d.episodes.map{e->e.copy(card=e.card.copy(seriesIdentity=group?.identity?:ContentIdentity.key(d.card),seriesRef=d.card.ref))})
    }
    suspend fun siteEpisodes(card:Card):List<Episode> {
        val parent=works?.item(card)?.identity?:ContentIdentity.key(card)
        return provider(card.ref.siteId).episodes(card).map{e->e.copy(card=e.card.copy(seriesIdentity=parent,seriesRef=card.ref))}
    }
    private val seasonSearches=object:LinkedHashMap<String,Long>(8,0.75f,true){override fun removeEldestEntry(e:MutableMap.MutableEntry<String,Long>?)=size>16}
    suspend fun episodes(card:Card):List<Episode> = episodeCatalog(card).episodes
    suspend fun episodeCatalog(card:Card):SeriesEpisodes {
        var group=works?.item(card)?:UnifiedItem(ContentIdentity.key(card),card,listOf(card))
        val discoveryFailures=mutableListOf<SiteFailure>()
        // Find sibling season pages on the originating site; no cross-site search is
        // required to display the already-known catalog. Strong identity rules gate additions.
        val enabled=metadataSites()
        if(works!=null)for(seed in group.alternatives.filter{it.sourceSeason!=null&&it.ref.siteId in enabled}.distinctBy{it.ref.siteId}){
            val key=group.identity+":"+seed.ref.siteId
            val fresh=synchronized(seasonSearches){seasonSearches[key]?.let{System.currentTimeMillis()-it<60000}==true}
            if(fresh)continue
            try{withTimeout(20000){
                val p=provider(seed.ref.siteId)
                val candidates=p.search(ContentIdentity.cleanTitle(seed.title,seed.year)).cards.filter{ContentIdentity.likelyRelated(seed,it)}.take(8)
                for(raw in candidates){
                    val checked=p.detail(raw).card
                    if(ContentIdentity.decide(seed,checked).state==IdentityState.SAME)works.observe(listOf(checked))
                }
                synchronized(seasonSearches){seasonSearches[key]=System.currentTimeMillis()}
            }}catch(e:CancellationException){if(e !is TimeoutCancellationException)throw e else discoveryFailures.add(SiteFailure(seed.ref.siteId,FailureKind.TIMEOUT,"Diğer sezon sayfaları zamanında alınamadı"))}
            catch(e:Exception){discoveryFailures.add(SiteFailure(seed.ref.siteId,(e as? DataFailure)?.kind?:FailureKind.PARSE,e.message?:"Diğer sezon sayfaları alınamadı"))}
        }
        if(works!=null)group=works.item(card)
        val variants=group.alternatives.filter{it.ref.siteId in enabled&&ContentIdentity.facts(it).kind==ContentKind.SERIES}.distinctBy{SeriesIdentity.sourceKey(it)}.ifEmpty{listOf(card).filter{it.ref.siteId in enabled}}
        val results=supervisorScope{val slots=Semaphore(2)
            variants.map{variant->async{slots.withPermit{
                try{val p=provider(variant.ref.siteId);val d=p.detail(variant);Triple(p.episodes(variant),null,d.seasons+listOfNotNull(variant.sourceSeason))}
                catch(e:CancellationException){throw e}catch(e:Exception){Triple(emptyList<Episode>(),SiteFailure(variant.ref.siteId,(e as? DataFailure)?.kind?:FailureKind.PARSE,e.message?:"Bölüm listesi alınamadı"),listOfNotNull(variant.sourceSeason))}
            }}}.awaitAll()
        }
        if(results.all{it.first.isEmpty()}&&results.any{it.second!=null})throw DataFailure(FailureKind.PARSE,results.firstNotNullOf{it.second}.message,"episodes")
        val merged=EpisodeMerge.combine(results.map{it.first},group.identity,card.ref.siteId,discoveryFailures+results.mapNotNull{it.second})
        return merged.copy(seasons=(merged.seasons+results.flatMap{it.third}).filter{it in 1..1000}.distinct().sorted())
    }
    fun trim(){invalidatePages();synchronized(seasonSearches){seasonSearches.clear()};providers.values.forEach{it.trim()}}
}
