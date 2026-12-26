package app.filmmerkezi.tv.core

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

internal class CatalogVisit(@Volatile var visible:Boolean,val refresh:Boolean=false,@Volatile var priority:Int=1):AbstractCoroutineContextElement(Key){
    internal var lastGrant=0L
    @Volatile internal var validUntil=Long.MAX_VALUE
    companion object Key:CoroutineContext.Key<CatalogVisit>
}

/** The visible catalog gets the first free slot. Playback can park all catalog reads. */
internal class CatalogQueue(private val capacity:Int=2){
    private class Ticket(val visit:CatalogVisit?,val provider:String?)
    private val lock=Any()
    private val waiting=mutableListOf<Ticket>()
    private val revision=MutableStateFlow(0L)
    private var grants=0L
    private val providerGrants=LinkedHashMap<String,Long>()
    private val activeProviders=mutableMapOf<String,Int>()
    private val order=compareBy<Ticket>{if(it.visit?.visible==true)it.visit.priority else 0}
        .thenBy{-(activeProviders[it.provider]?:0)}
        .thenByDescending{it.provider?.let(providerGrants::get)?:0L}
        .thenByDescending{it.visit?.lastGrant?:0L}
    private var active=0
    private var paused=false
    private val calls=mutableSetOf<Job>()
    private class PlaybackPriority:CancellationException()

    fun prioritizePlayback(value:Boolean) {
        val parked=synchronized(lock){
            if(paused==value)return
            paused=value
            revision.value++
            if(value) calls.toList() else emptyList()
        }
        parked.forEach{it.cancel(PlaybackPriority())}
    }

    suspend fun <T> withSlot(provider:String?=null,block:suspend()->T):T {
        while(true){
            try{return runSlot(provider,block)}
            catch(_:PlaybackPriority){currentCoroutineContext().ensureActive()}
        }
    }

    private suspend fun <T> runSlot(provider:String?,block:suspend()->T):T {
        val context=currentCoroutineContext()
        val ticket=Ticket(context[CatalogVisit],provider)
        var granted=false
        synchronized(lock){waiting.add(ticket)}
        try{
            while(!granted){
                context.ensureActive()
                val seen=synchronized(lock){
                    val next=waiting.filter{it.provider==null||it.provider !in activeProviders}.maxWithOrNull(order)
                    if(!paused&&active<capacity&&next===ticket){
                        val grant=++grants
                        ticket.visit?.lastGrant=grant
                        provider?.let{site->
                            providerGrants.remove(site)
                            providerGrants[site]=grant
                            if(providerGrants.size>64)providerGrants.remove(providerGrants.keys.first())
                            activeProviders[site]=(activeProviders[site]?:0)+1
                        }
                        waiting.remove(ticket);active++;granted=true;revision.value++
                    }
                    revision.value
                }
                if(!granted)revision.first{it!=seen}
            }
            context.ensureActive()
            return coroutineScope{
                val call=async(start=CoroutineStart.LAZY){block()}
                synchronized(lock){if(paused)call.cancel(PlaybackPriority())else calls.add(call)}
                try{call.await()}finally{synchronized(lock){calls.remove(call)}}
            }
        }finally{
            synchronized(lock){
                if(granted){
                    active--
                    provider?.let{site->
                        val remaining=activeProviders.getValue(site)-1
                        if(remaining==0)activeProviders.remove(site)else activeProviders[site]=remaining
                    }
                }else waiting.remove(ticket)
                revision.value++
            }
        }
    }
}
