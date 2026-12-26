package app.filmmerkezi.tv.updates

import app.filmmerkezi.addon.BuiltinEntry
import app.filmmerkezi.tv.core.*
import app.filmmerkezi.tv.pluginapi.PluginHost
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DiziFilmNowTest {
    private val base="https://dizifilmnow.com"
    private val site=SiteSpec("filmizlebabam","P013",base,"/api/public/search?q=","/filmler","a.poster-card",".poster-title",seriesPath="/diziler")
    private val original=Sites.get("filmizlebabam")
    @org.junit.Before fun installMetadata(){Sites.updateMetadata(site)}
    @org.junit.After fun restoreMetadata(){Sites.updateMetadata(original)}
    private fun movie(kind:String="movie")=JSONObject().put("id",41).put("kind",kind).put("slug","test-film").put("title","Test Film")
        .put("original_title","Original Film").put("year",2023).put("rating","8.7").put("poster","/media/tmdb/w500/example.jpg")
        .put("overview","Example overview").put("data",JSONObject().put("genres",JSONArray(listOf("Aksiyon"))).put("countries",JSONArray(listOf("US")))
            .put("runtime",120).put("external_ids",JSONObject().put("imdb_id","tt1234567")))
    private fun call(operation:String,input:JSONObject,responder:(JSONObject)->JSONObject):JSONObject {
        val host=object:PluginHost {
            override fun cancelled()=false
            override fun storage(operation:String,key:String,value:String)=""
            override fun resolver(id:String,operation:String,payload:String):String=error("No external resolver expected")
            override fun request(payload:String):String {
                val request=JSONObject(payload)
                return JSONObject().put("url",request.getString("url")).put("body",responder(request).toString()).put("code",200).put("headers",JSONObject()).toString()
            }
        }
        return JSONObject(BuiltinEntry().call(operation,input.put("site",PluginWire.site(site)).toString(),host))
    }
    @Test fun searchAndMovieDetailKeepIdentityAndDoNotMislabelGenericRatingAsImdb() {
        val search=call("search",JSONObject().put("query","test")){JSONObject().put("items",JSONArray().put(movie())).put("page",1).put("total",1)}
        val card=PluginWire.page(search).cards.single()
        assertEquals("filmizlebabam",card.ref.siteId);assertEquals("$base/film/test-film",card.ref.pageUrl)
        assertEquals(2023,card.year);assertEquals("Original Film",card.originalTitle);assertEquals("tt1234567",card.imdbId)
        assertNull(card.imdb);assertEquals(listOf("US"),card.productionCountries)
        val detail=PluginWire.detail(call("detail",JSONObject().put("card",Contracts.card(card))){movie()})
        assertEquals("120 dk",detail.duration);assertEquals("41",detail.options.single().fields["contentId"])
        assertTrue(detail.card.identityEvidence!!.detailChecked)
    }
    @Test fun playbackUsesPublicSessionProtocolAndRejectsForeignMedia() {
        val option=SourceOption("qa",ContentRef(site.id,"$base/film/test-film"),"P013","$base/film/test-film","dfn-api",fields=mapOf("contentId" to "41"))
        val session="abcde12345678901"
        val result=call("resolve",JSONObject().put("option",Contracts.option(option))){request->
            assertEquals("POST",request.getString("method"))
            assertEquals(41,JSONObject(request.getString("body")).getInt("contentId"))
            JSONObject().put("id",session).put("state","ready").put("src","/api/public/playback/session/$session/master.m3u8")
        }
        assertEquals(StreamType.HLS,PluginWire.source(result).type)
        assertEquals(base,PluginWire.source(result).headers["Origin"])
        assertThrows(Exception::class.java){call("resolve",JSONObject().put("option",Contracts.option(option))){
            JSONObject().put("id",session).put("state","ready").put("src","https://other.example/$session/master.m3u8")}}
    }
    @Test fun seriesSeasonsAndEpisodesRetainTheirParentAndRejectAnotherSeries() {
        val seed=Card(ContentRef(site.id,"$base/dizi/test-film",ContentKind.SERIES),"Test Film")
        fun answer(request:JSONObject,wrong:Boolean=false):JSONObject {
            val url=request.getString("url")
            if("/content/" in url)return movie("tv")
            val season=if("season=2" in url)2 else 1
            return JSONObject().put("series",JSONObject().put("id",if(wrong)42 else 41)).put("season",season)
                .put("seasons",JSONArray().put(JSONObject().put("number",1)).put(JSONObject().put("number",2)))
                .put("hasMore",false).put("items",JSONArray().put(JSONObject().put("id",season*10).put("content_id",41)
                    .put("season_number",season).put("episode_number",1).put("title","Episode")))
        }
        val result=PluginWire.detail(call("detail",JSONObject().put("card",Contracts.card(seed))){answer(it)})
        assertEquals(listOf(1,2),result.seasons);assertEquals(listOf(EpisodeNumber(1,1),EpisodeNumber(2,1)),result.episodes.map{it.number})
        assertTrue(result.options.isEmpty());assertTrue(result.episodes.all{it.series==seed.ref&&it.card.ref.kind==ContentKind.EPISODE})
        assertThrows(Exception::class.java){call("detail",JSONObject().put("card",Contracts.card(seed))){answer(it,true)}}
    }
}
