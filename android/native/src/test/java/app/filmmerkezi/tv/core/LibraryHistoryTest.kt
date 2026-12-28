package app.filmmerkezi.tv.core

import org.junit.Assert.*
import org.junit.Test

class LibraryHistoryTest {
    private fun episode(series:String,number:Int,at:Long,site:String="fixture"):LibraryRecord {
        val card=Card(ContentRef(site,"https://fixture.example/$series/$number",ContentKind.EPISODE),"Episode $number",
            seriesIdentity=series,seriesRef=ContentRef(site,"https://fixture.example/$series",ContentKind.SERIES),
            episodeNumber=EpisodeNumber(1,number))
        return LibraryRecord("$site:$series:$number",card,false,number*1000L,100000,at,at)
    }
    @Test fun oneSeriesKeepsMostRecentlyWatchedEpisodeAndItsPosition() {
        val rows=listOf(episode("show",1,30),episode("show",2,20),episode("show",3,10))
        val group=LibraryHistory.groups(rows).single()
        assertEquals(3,group.members.size)
        assertEquals(EpisodeNumber(1,1),group.recent.card.episodeNumber)
        assertEquals(1000L,group.recent.positionMs)
        assertEquals(rows.first().card.ref,group.recent.card.ref)
        assertEquals(rows,group.members)
    }
    @Test fun confirmedSeriesIdentityGroupsSitesAndPreservesStableFocusKey() {
        val first=LibraryHistory.latest(listOf(episode("work:show",1,10))).single()
        val next=LibraryHistory.latest(listOf(episode("work:show",1,10),episode("work:show",2,20,"other"))).single()
        assertEquals(first.identity,next.identity)
        assertEquals("other",next.card.ref.siteId)
    }
    @Test fun unknownParentsAndDifferentSeriesWithSameTitleStaySeparate() {
        val one=episode("one",1,10)
        val two=episode("two",1,20).copy(card=episode("two",1,20).card.copy(title=one.card.title))
        val unknown=episode("unknown",1,30).let{it.copy(card=it.card.copy(seriesIdentity="",seriesRef=null))}
        val otherUnknown=episode("unknown",2,40).let{it.copy(card=it.card.copy(seriesIdentity="",seriesRef=null))}
        assertEquals(4,LibraryHistory.latest(listOf(one,two,unknown,otherUnknown)).size)
    }
    @Test fun groupingPrecedesPaginationAndDoesNotEraseOlderEpisodeRecords() {
        val rows=(1..70).map{episode("one",it,it.toLong())}+episode("two",1,1)
        assertEquals(2,LibraryHistory.latest(rows).take(60).size)
        assertEquals(71,rows.size)
        assertEquals(70,LibraryHistory.groups(rows).first().members.size)
    }
    @Test fun legacySeriesReferenceCanJoinAnExplicitParentIdentity() {
        val known=episode("show",1,10)
        val legacy=episode("show",2,20).let{it.copy(card=it.card.copy(seriesIdentity=""))}
        assertEquals(1,LibraryHistory.latest(listOf(known,legacy)).size)
        val film=known.copy(identity="film",card=Card(ContentRef("fixture","https://fixture.example/film"),known.card.title))
        assertEquals(2,LibraryHistory.latest(listOf(known,film)).size)
    }
}
