package app.filmmerkezi.tv.updates

import app.filmmerkezi.tv.core.ContentIdentity
import app.filmmerkezi.tv.core.TextKey

/** Local M3U title/year grouping, never verified site identity or a cross-catalogue WorkId. */
internal object IptvMovieIdentity {
    data class Movie(val key:String,val title:String,val year:Int) {
        val display get()="$title ($year)"
    }
    private val bracketYear=Regex("[\\(\\[]((?:18|19|20)[0-9]{2})[\\)\\]]")
    private val endingYear=Regex("(?:\\s*[\\(\\[]((?:18|19|20)[0-9]{2})[\\)\\]]|\\s+((?:18|19|20)[0-9]{2}))$")
    private val bracketNoise=Regex("(?i)\\s*[\\(\\[]\\s*(?:[248]k|[0-9]{3,4}p(?:[0-9]{2})?|full[ -]*hd|fhd|uhd|hd|sd|tr|en|multi|dual|türkçe dublaj|turkce dublaj|türkçe altyazılı|turkce altyazili)\\s*[\\)\\]]\\s*$")
    private val quality=Regex("(?i)(?:\\s+|\\s*[-–—|]\\s*)(?:[248]k|[0-9]{3,4}p(?:[0-9]{2})?|full[ -]*hd|fhd|uhd|hd|sd)\\s*$")
    fun movie(name:String):Movie? {
        var value=name.trim()
        for(i in 0 until 6){val next=ContentIdentity.cleanTitle(bracketNoise.replace(quality.replace(value,""),"")).trim();if(next==value)break;value=next}
        val match=endingYear.find(value)?:return null
        val year=(match.groups[1]?.value?:match.groups[2]?.value)?.toIntOrNull()?:return null
        if(bracketYear.findAll(value).map{it.groupValues[1].toInt()}.any{it!=year})return null
        val title=ContentIdentity.cleanTitle(value.take(match.range.first).trim(),year)
        val folded=TextKey.fold(title)
        if(folded.isBlank())return null
        return Movie(UpdateProtocol.sha(("iptv-movie-v1|$year|$folded").toByteArray()),title,year)
    }
    fun eligible(channel:LiveChannel)=channel.mediaKind==IptvMediaKind.VOD&&channel.listId.isNotEmpty()&&channel.xtreamOrigin.isEmpty()&&!channel.sitePackage
    fun key(channel:LiveChannel)=if(eligible(channel))channel.movieKey.ifBlank{movie(channel.name)?.key.orEmpty()}else ""
    fun display(key:String)="iptv-movie:$key"
}
