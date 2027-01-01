package app.filmmerkezi.tv.updates

internal enum class IptvMediaFormat(val mime:String) {
    HLS("application/x-mpegURL"),DASH("application/dash+xml"),MP4("video/mp4"),
    MATROSKA("video/x-matroska"),WEBM("video/webm"),MPEG_TS("video/mp2t"),HTML("text/html"),UNKNOWN("")
}

/** Container evidence only; codec acceptance still belongs to Media3 and the device decoders. */
internal object IptvMediaSignature {
    const val PREFIX_BYTES=4096
    fun detect(data:ByteArray):IptvMediaFormat {
        val text=data.toString(Charsets.UTF_8).removePrefix("\uFEFF").trimStart()
        if(text.startsWith("#EXTM3U"))return IptvMediaFormat.HLS
        if(text.startsWith("<MPD")||text.startsWith("<?xml")&&text.contains("<MPD"))return IptvMediaFormat.DASH
        if(text.startsWith("<!doctype html",true)||text.startsWith("<html",true)||text.startsWith("<head",true)||text.startsWith("<body",true))return IptvMediaFormat.HTML
        if(data.size>=4&&data[0]==0x1a.toByte()&&data[1]==0x45.toByte()&&data[2]==0xdf.toByte()&&data[3]==0xa3.toByte())
            return if(data.take(256).toByteArray().toString(Charsets.ISO_8859_1).contains("webm"))IptvMediaFormat.WEBM else IptvMediaFormat.MATROSKA
        if(data.size>=8) {
            val atom=String(data,4,4,Charsets.US_ASCII)
            val size=(0..3).fold(0L){v,i->(v shl 8)+(data[i].toInt() and 255)}
            if(size>=8&&atom in setOf("ftyp","styp","moov","mdat","free","wide"))return IptvMediaFormat.MP4
        }
        // Three complete 188-byte sync positions, never a Content-Type override for arbitrary HTML.
        if(data.size>=377&&(0..minOf(187,data.size-377)).any{start->
            data[start]==0x47.toByte()&&data[start+188]==0x47.toByte()&&data[start+376]==0x47.toByte()
        })return IptvMediaFormat.MPEG_TS
        return IptvMediaFormat.UNKNOWN
    }
}
