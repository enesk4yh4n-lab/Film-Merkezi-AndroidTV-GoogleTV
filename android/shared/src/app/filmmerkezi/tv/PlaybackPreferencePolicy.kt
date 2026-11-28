package app.filmmerkezi.tv

import java.text.Normalizer
import java.util.Locale

object PlaybackPreferencePolicy {
    fun normalizedLanguage(value:String?)=when(val v=value.orEmpty().lowercase().substringBefore('-').substringBefore('_')){"tur"->"tr";"eng"->"en";"deu","ger"->"de";"fra","fre"->"fr";else->v}
    fun matches(a:String?,b:String?)=normalizedLanguage(a).isNotBlank()&&normalizedLanguage(a)==normalizedLanguage(b)
    private val turkish=Regex("\\b(?:turkce|turkish|turk|tur|tr)\\b")
    private val dub=Regex("\\b(?:dublaj|dubbed|dub)\\b")
    private val subtitle=Regex("\\b(?:altyazi(?:li)?|subtitles?|subbed)\\b")
    private val dual=Regex("\\bdual\\b")
    private fun label(value:String)=Normalizer.normalize(value.replace('ı','i').lowercase(Locale.ROOT),Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"),"")
    fun trackLanguage(language:String?,name:String?):String {
        val normalized=normalizedLanguage(language)
        return if(normalized.isBlank()||normalized=="und"){
            if(turkish.containsMatchIn(label(name.orEmpty())))"tr"else normalized
        }else normalized
    }
    /** Provider labels help choose among already discovered sources. Media3 still verifies actual tracks. */
    fun turkishSourcePriority(name:String):Int {
        val value=label(name)
        val explicitTurkish=turkish.containsMatchIn(value)
        return when{
            explicitTurkish&&dub.containsMatchIn(value)||dual.containsMatchIn(value)->2
            explicitTurkish&&subtitle.containsMatchIn(value)->1
            else->0
        }
    }
    fun subtitleAllowed(policy:SubtitlePolicy,audio:String?,forced:Boolean)=when(policy){
        SubtitlePolicy.OFF->false;SubtitlePolicy.ON->true;SubtitlePolicy.AUTO->!matches(audio,"tr")||forced
    }
    fun autoVideoAllowed(height:Int,fps:Float,settings:PlaybackSettings):Boolean = settings.preferredHeight>0||
        ((settings.autoMaxHeight==0||height<=0||height<=settings.autoMaxHeight)&&(settings.autoMaxFps==0||fps<=0||fps<=settings.autoMaxFps+0.01f))
}
