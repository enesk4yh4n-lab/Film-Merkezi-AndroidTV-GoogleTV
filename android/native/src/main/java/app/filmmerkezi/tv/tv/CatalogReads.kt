package app.filmmerkezi.tv.tv

import app.filmmerkezi.tv.core.CatalogVisit
import app.filmmerkezi.tv.core.CatalogCachePolicy
import app.filmmerkezi.tv.core.UnifiedPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch

/** The Activity owns the first-page reads; replacing a screen only replaces its observer. */
internal class CatalogReads(private val scope: CoroutineScope,private val now:()->Long={System.currentTimeMillis()}) {
    private data class Result(
        val page: UnifiedPage? = null,
        val done: Boolean = false,
        val error: Throwable? = null,
        val completedAt:Long=0,
    )

    private class Read(val visit: CatalogVisit) {
        val result = MutableStateFlow(Result())
        lateinit var job: Job
    }

    private val reads = LinkedHashMap<String, Read>(12, 0.75f, true)
    private var visible = emptyMap<String,Int>()
    private val forceNext=mutableSetOf<String>()
    fun expired(key:String):Boolean {
        val read=reads[key]?:return true
        val result=read.result.value
        return result.done&&(!CatalogCachePolicy.fresh(result.completedAt,now())||now()>=read.visit.validUntil||
            (result.error!=null||result.page?.failures?.isNotEmpty()==true||result.page?.coverage?.any{it.partial}==true)&&now()-result.completedAt>=30_000)
    }

    fun prioritize(keys: Map<String,Int>) {
        visible = keys
        reads.forEach { (key, read) ->
            read.visit.priority=visible[key]?:0
            read.visit.visible=key in visible
        }
    }

    fun observe(key: String, load: () -> Flow<UnifiedPage>): Flow<UnifiedPage> = flow {
        if(expired(key))reads.remove(key)
        val read = reads[key] ?: Read(CatalogVisit(key in visible,forceNext.remove(key),visible[key]?:0)).also { entry ->
            reads[key] = entry
            entry.job = scope.launch(entry.visit, start = CoroutineStart.LAZY) {
                try {
                    load().collect { entry.result.value = Result(page = it) }
                    entry.result.value = entry.result.value.copy(done = true,completedAt=now())
                } catch (e: CancellationException) {
                    entry.result.value = entry.result.value.copy(done = true, error = e,completedAt=now())
                    throw e
                } catch (e: Exception) {
                    entry.result.value = entry.result.value.copy(done = true, error = e,completedAt=now())
                }
            }
            trimTo(12)
            entry.job.start()
        }
        read.result.transformWhile { state ->
            state.error?.let { throw it }
            state.page?.let { emit(it) }
            !state.done
        }.collect { emit(it) }
    }

    fun invalidate(keys: Set<String>) {
        keys.forEach { reads.remove(it)?.job?.cancel() }
    }

    fun refresh(keys:Set<String>){invalidate(keys);forceNext.addAll(keys)}

    fun cancelActive(): List<Job> {
        val active = reads.filterValues { !it.result.value.done }
        invalidate(active.keys)
        return active.values.map { it.job }
    }

    fun clear(){forceNext.clear();invalidate(reads.keys.toSet())}

    fun trimTo(count: Int) {
        reads.entries.filter { it.value.result.value.done && it.key !in visible }
            .take((reads.size - count).coerceAtLeast(0)).forEach { reads.remove(it.key) }
    }
}
