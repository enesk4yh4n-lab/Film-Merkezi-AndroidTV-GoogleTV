package app.filmmerkezi.tv.tv

import app.filmmerkezi.tv.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test

class CatalogReadsExpiryTest {
    @Test fun completedReadsExpireAndManualRefreshBypassesFreshness()=runBlocking {
        var now=1000L;var calls=0
        val reads=CatalogReads(this){now}
        suspend fun read()=reads.observe("films"){flow{calls++;emit(UnifiedPage(emptyList(),emptyMap(),emptyList()))}}.last()
        read();now+=CatalogCachePolicy.FRESH_MS-1;read();assertEquals(1,calls)
        now++;read();assertEquals(2,calls)
        reads.refresh(setOf("films"));read();assertEquals(3,calls)
        reads.clear()
    }
    @Test fun cacheReadCannotExtendOriginalProviderFreshness()=runBlocking {
        var now=1000L;var calls=0
        val reads=CatalogReads(this){now}
        suspend fun read()=reads.observe("films"){flow{calls++;currentCoroutineContext()[CatalogVisit]!!.validUntil=2000;emit(UnifiedPage(emptyList(),emptyMap(),emptyList()))}}.last()
        read();now=1999;read();assertEquals(1,calls)
        now=2000;read();assertEquals(2,calls);reads.clear()
    }
}
