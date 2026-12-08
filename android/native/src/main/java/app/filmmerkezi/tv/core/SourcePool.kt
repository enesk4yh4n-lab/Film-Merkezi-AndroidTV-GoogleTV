package app.filmmerkezi.tv.core

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.selects.onTimeout

data class SourcePool(val options:List<SourceOption>,val pending:Boolean,val progress:String="",val errors:List<SiteFailure> = emptyList())
fun SourceOption.scoped():SourceOption {
    val code=Sites.displayCode(content.siteId)
    val name=runCatching{Sites.get(content.siteId).name}.getOrDefault("")
    val clean=if(name.isNotBlank()&&label.startsWith(name+" · "))label.removePrefix(name+" · ")else label
    return copy(id=if(id.startsWith(content.siteId+"|"))id else content.siteId+"|"+TextKey.hash(content.pageUrl)+"|"+id,
        label=if(clean.startsWith(code+" · "))clean else code+" · "+clean)
}
internal fun SourcePool.withResolutionFailures(failures:Map<String,String>):SourcePool {
    if(failures.isEmpty())return this
    return copy(options=options.map{option->
        val failure=failures[option.id]
        if(option.state==OptionState.AVAILABLE&&failure!=null)option.copy(reason=failure)else option
    })
}

class SourcePoolService(private val repository:CatalogRepository,private val works:WorkStore,private val discovery:AlternativeDiscovery,private val allowed:(String)->Boolean={true},private val hideAdult:()->Boolean={false}){
    fun episode(item:UnifiedItem,crossSite:Boolean,gate:suspend()->Unit={},force:Boolean=false):Flow<SourcePool> =
        EpisodeSourcePool.observe(item.copy(alternatives=item.alternatives.filter{allowed(it.ref.siteId)}),crossSite,{c->
            if(!allowed(c.ref.siteId))throw DataFailure(FailureKind.ACCESS,"Bu sitenin kaynakları kapalı","site-settings")
            repository.detail(c).also{if(hideAdult()&&AdultContent.blocked(it.card))throw DataFailure(FailureKind.ACCESS,"Yetişkin filtresi","adult-filter")}
        },{known->observe(item.card,emptyList(),true,gate,known,force)},gate)
    fun observe(card:Card,initial:List<SourceOption>,crossSite:Boolean,gate:suspend()->Unit={},knownEpisodes:Set<String> = emptySet(),force:Boolean=false):Flow<SourcePool> = flow{
        val options=initial.filter{allowed(it.content.siteId)}.map{it.scoped()}.toMutableList();val loaded=mutableSetOf(card.ref.siteId+":"+card.ref.pageUrl)
        emit(SourcePool(options.toList(),crossSite))
        if(!crossSite)return@flow
        if(card.ref.kind==ContentKind.EPISODE&&!EpisodeSourcePool.canDiscover(card)){
            emit(SourcePool(options.toList(),false,"Siteler arasında bölüm numarası doğrulanamadı"));return@flow
        }
        val target=if(card.ref.kind==ContentKind.EPISODE){
            works.cached(card.seriesIdentity)?.card?:card.seriesRef?.let{Card(it,card.title.substringBefore(" · "),year=card.year)}
                ?:return@flow emit(SourcePool(options.toList(),false,"Dizi kimliği bulunamadı"))
        }else card
        val errors=mutableListOf<SiteFailure>()
        val finished=withTimeoutOrNull(90000){discovery.discover(target,force=force,background=true,gate=gate).collect{found->
            for(variant in found.item.alternatives){
                if(!allowed(variant.ref.siteId)||hideAdult()&&AdultContent.blocked(found.item))continue
                val source=variant.ref.siteId+":"+variant.ref.pageUrl
                if(!loaded.add(source))continue
                try{
                    gate()
                    val detail=if(card.ref.kind==ContentKind.EPISODE){
                        val number=card.episodeNumber?:continue
                        val episode=repository.siteEpisodes(variant).firstOrNull{it.number==number}?:continue
                        if(SeriesIdentity.sourceKey(episode.card) in knownEpisodes)continue
                        if(!EpisodeMerge.explicit(episode)){
                            options.add(SourceOption("unverified-episode",episode.card.ref,"Bölüm numarası doğrulanamadı",episode.card.ref.pageUrl,state=OptionState.UNSUPPORTED,reason="Site sayfa numarası başka sitenin bölümüyle eşleştirilemedi").scoped())
                            emit(SourcePool(options.toList(),true,"Bölüm eşleşmesi doğrulanamadı",found.failures+errors));continue
                        }
                        repository.detail(episode.card)
                    }else repository.detail(variant)
                    if(hideAdult()&&AdultContent.blocked(detail.card))continue
                    val added=detail.options.filter{allowed(it.content.siteId)}.map{it.scoped()};options.addAll(added.filter{a->options.none{it.id==a.id}})
                }catch(e:CancellationException){throw e}catch(e:Exception){errors.add(SiteFailure(variant.ref.siteId,(e as? DataFailure)?.kind?:FailureKind.PARSE,e.message?:"Kaynak listesi alınamadı"))}
                emit(SourcePool(options.toList(),true,"Kaynaklar güncelleniyor",found.failures+errors))
            }
            emit(SourcePool(options.toList(),found.running,"Siteler: ${found.completed}/${found.total}",found.failures+errors))
        };true}?:false
        if(!finished)emit(SourcePool(options.toList(),false,"Kaynak keşfi süre sınırı; sonuç kısmi",errors+SiteFailure("all",FailureKind.TIMEOUT,"Kaynak keşfi süre sınırı")))
    }
}

/** Race metadata only; one winning source is handed to the sole decoder/player. */
object FirstReadySource {
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun await(pool:StateFlow<SourcePool>,onFailure:(SourceOption,Throwable)->Unit={_,_->},priority:(SourceOption)->Int={0},resolve:suspend(SourceOption)->ResolvedSource):Pair<SourceOption,ResolvedSource> = withTimeout(60000){
        supervisorScope{
            val changes=Channel<Unit>(Channel.CONFLATED);val results=Channel<Pair<SourceOption,Result<ResolvedSource>>>(2)
            val observer=launch{pool.collect{changes.trySend(Unit)}};val tried=mutableSetOf<String>();val jobs=mutableMapOf<String,Job>()
            val ranks=mutableMapOf<String,Int>();var last:Throwable?=null
            var fallback:Pair<SourceOption,ResolvedSource>?=null
            var fallbackDeadline=0L
            try{
                while(true){
                    val fallbackRank=fallback?.let{priority(it.first)}?:-1
                    val eligible=pool.value.options.filter{it.state==OptionState.AVAILABLE&&it.id !in tried&&priority(it)>fallbackRank}.sortedByDescending(priority)
                    for(option in eligible.take(2-jobs.size)){
                        tried.add(option.id)
                        ranks[option.id]=priority(option)
                        jobs[option.id]=launch {
                            val result = try {
                                Result.success(resolve(option))
                            } catch (e: TimeoutCancellationException) {
                                currentCoroutineContext().ensureActive()
                                Result.failure(DataFailure(FailureKind.TIMEOUT,"Kaynak çözümleme zaman aşımına uğradı","resolve",cause=e))
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Result.failure(e)
                            }
                            results.send(option to result)
                        }
                    }
                    if(fallback!=null&&ranks.values.none{it>fallbackRank})return@supervisorScope fallback
                    if(jobs.isEmpty()&&!pool.value.pending){
                        val failure=pool.value.errors.singleOrNull()
                        throw last?:failure?.let{DataFailure(it.kind,it.message,"source-pool",it.code)}
                            ?:DataFailure(FailureKind.UNSUPPORTED,"Oynatılabilir kaynak bulunamadı","source-pool")
                    }
                    val remaining=if(fallback==null)0 else ((fallbackDeadline-System.nanoTime())/1_000_000L).coerceAtLeast(0L)
                    if(fallback!=null&&remaining==0L)return@supervisorScope fallback
                    val result=select<Pair<SourceOption,Result<ResolvedSource>>?>{
                        results.onReceive{it};changes.onReceive{null}
                        if(fallback!=null)onTimeout(remaining){null}
                    }
                    if(result!=null){
                        jobs.remove(result.first.id);ranks.remove(result.first.id)
                        if(result.second.isSuccess){
                            if(fallback==null)fallbackDeadline=System.nanoTime()+1_500_000_000L
                            if(fallback==null||priority(result.first)>fallbackRank)fallback=result.first to result.second.getOrThrow()
                            continue
                        }
                        last=result.second.exceptionOrNull()
                        if(last!=null)onFailure(result.first,last)
                    }
                }
                @Suppress("UNREACHABLE_CODE") error("unreachable")
            }finally{observer.cancel();jobs.values.forEach{it.cancel()};changes.close();results.close()}
        }
    }
}
