package app.filmmerkezi.tv.updates

import org.junit.Assert.*
import org.junit.Test

class IptvMovieIdentityTest {
    @Test fun sameTitleAndYearIgnorePresentationSuffixes() {
        val key=IptvMovieIdentity.movie("Balerin (2025)")!!.key
        for(name in listOf("Balerin 2025 1080p","Balerin (2025) Türkçe Dublaj","BALERİN [2025] [TR]","Balerin (2025) [Full HD]"))
            assertEquals(name,key,IptvMovieIdentity.movie(name)?.key)
    }
    @Test fun remakesAndInstallmentsAreNotCollapsed() {
        assertNotEquals(IptvMovieIdentity.movie("Dune (1984)")!!.key,IptvMovieIdentity.movie("Dune (2021)")!!.key)
        assertNotEquals(IptvMovieIdentity.movie("Film 1 (2025)")!!.key,IptvMovieIdentity.movie("Film 2 (2025)")!!.key)
        assertNotEquals(IptvMovieIdentity.movie("Film: Başlangıç (2025)")!!.key,IptvMovieIdentity.movie("Film: Dönüş (2025)")!!.key)
        assertEquals("1917",IptvMovieIdentity.movie("1917 (2019)")!!.title)
        assertEquals("Blade Runner 2049",IptvMovieIdentity.movie("Blade Runner 2049 (2017)")!!.title)
    }
    @Test fun unknownOrConflictingYearsRemainUnmerged() {
        for(name in listOf("Balerin","Balerin HD","Balerin (1990) (2025)","(2025)"))assertNull(name,IptvMovieIdentity.movie(name))
    }
    @Test fun onlyM3uMoviesAreGroupedAndRawSourcesSurvive() {
        fun row(id:String,kind:IptvMediaKind=IptvMediaKind.VOD)=LiveChannel(id,"Balerin (2025)","Dram","https://media.example.org/$id.mp4",false,
            listId=id,source=id,mediaKind=kind,requestHeaders=mapOf("User-Agent" to id))
        val inputs=listOf(row("a"),row("b"),row("c",IptvMediaKind.SERIES),row("d",IptvMediaKind.LIVE))
        val grouped=LiveChannels.groupChannels(inputs)
        assertEquals(3,grouped.size)
        val movie=grouped.first();assertTrue(movie.movieGroup);assertEquals(2,movie.sourceCount)
        assertEquals(listOf("a","b"),movie.variants.map{it.id});assertEquals("b",movie.variants[1].requestHeaders["User-Agent"])
        assertEquals(movie.id,LiveChannels.groupChannels(listOf(row("b"),row("a"))).first().id)
        assertEquals(2,LiveChannels.groupChannels(listOf(row("x").copy(name="Yılsız"),row("y").copy(name="Yılsız"))).size)
        assertEquals(2,LiveChannels.groupChannels(listOf(row("x").copy(xtreamOrigin="https://account.example.org"),row("y").copy(xtreamOrigin="https://account.example.org"))).size)
    }
    @Test fun liveNamesCannotCollideWithTheMovieNamespace() {
        val row=LiveChannel("live-source","movie:abc","TV","https://media.example.org/live.m3u8",false,listId="live")
        val grouped=LiveChannels.groupChannels(listOf(row)).single()
        assertFalse(grouped.movieGroup)
        assertEquals(UpdateProtocol.sha("live:movie:abc".toByteArray()),grouped.id)
    }

}
