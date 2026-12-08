package app.filmmerkezi.tv.core

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class DetailFallbackTest {
    private val card=Card(ContentRef("first","https://first.example/film/",ContentKind.MOVIE),"A movie",year=2026,imdbId="tt1234567")
    private val other=card.copy(ref=ContentRef("second","https://second.example/film/",ContentKind.MOVIE))
    @Test fun http503UsesKnownSameWorkAndPreservesSourcePage()=runBlocking {
        val calls=mutableListOf<String>()
        val result=DetailFallback.read(card,{listOf(other)},{setOf("second")}){c->calls.add(c.ref.siteId)
            if(c==card)throw DataFailure(FailureKind.HTTP,"503","http",503)else Detail(c,options=listOf(SourceOption("only",c.ref,"Source",c.ref.pageUrl)))}
        assertEquals(listOf("first","second"),calls);assertEquals(other.ref,result.card.ref)
        assertEquals(other.ref,result.options.single().content)
    }
    @Test fun wrongIdentityDisabledSiteAndEpisodeAreNeverSubstituted()=runBlocking {
        for(anchor in listOf(card,card.copy(ref=card.ref.copy(kind=ContentKind.EPISODE)))){
            val calls=mutableListOf<String>()
            try{DetailFallback.read(anchor,{listOf(other.copy(imdbId="tt7654321"),other.copy(ref=other.ref.copy(siteId="disabled")))},{setOf("second")}){
                calls.add(it.ref.siteId);throw DataFailure(FailureKind.HTTP,"503","http",503)};fail("Failure expected")}
            catch(e:DataFailure){assertEquals(503,e.httpCode)}
            assertEquals(listOf("first"),calls)
        }
    }
    @Test fun cancellationAndStorageErrorsAreNotHidden()=runBlocking {
        for(error in listOf(CancellationException("cancel"),DataFailure(FailureKind.STORAGE,"store"))){
            var inspected=false
            try{DetailFallback.read(card,{inspected=true;listOf(other)},{setOf("second")}){throw error};fail("Failure expected")}
            catch(e:Exception){assertSame(error,e)}
            assertFalse(inspected)
        }
    }
}
