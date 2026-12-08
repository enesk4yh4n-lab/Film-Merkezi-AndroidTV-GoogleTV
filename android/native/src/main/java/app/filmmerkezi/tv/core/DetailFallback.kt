package app.filmmerkezi.tv.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** Only page display may fall back; source resolution still reads its exact provider page. */
internal object DetailFallback {
    suspend fun read(card:Card,known:suspend()->List<Card>,allowed:()->Set<String>,load:suspend(Card)->Detail):Detail {
        val failure=try{return load(card)}catch(e:CancellationException){throw e}catch(e:DataFailure){
            if(e.kind !in setOf(FailureKind.NETWORK,FailureKind.TIMEOUT,FailureKind.HTTP,FailureKind.ACCESS,FailureKind.PARSE)||
                e.stage=="adult-filter"||card.ref.kind !in setOf(ContentKind.MOVIE,ContentKind.SERIES))throw e
            e
        }
        val candidates=known().filter{candidate->candidate.ref.id!=card.ref.id&&candidate.ref.siteId in allowed()&&
            candidate.ref.kind==card.ref.kind&&candidate.sourceSeason==card.sourceSeason&&
            ContentIdentity.decide(card,candidate).state==IdentityState.SAME}.distinctBy{it.ref.id}.take(2)
        val found=withTimeoutOrNull(12_000){
            for(candidate in candidates){
                val detail=try{load(candidate)}catch(e:CancellationException){throw e}catch(_:DataFailure){continue}
                if(detail.card.ref.kind==card.ref.kind&&detail.card.sourceSeason==card.sourceSeason&&
                    ContentIdentity.decide(card,detail.card).state==IdentityState.SAME)return@withTimeoutOrNull detail
            }
            null
        }
        return found?:throw failure
    }
}
