package app.filmmerkezi.tv

/** Some bounded 8-bit AVC streams overstate their SPS level. Never change the
 * profile or the stream: this only permits a watchdog-bounded decoder attempt. */
internal object AvcLevelProbe {
    private val codec = Regex("^(avc[13])\\.([0-9a-f]{4})([0-9a-f]{2})$", RegexOption.IGNORE_CASE)
    fun isHigh10(value: String?): Boolean =
        value?.let(codec::matchEntire)?.groupValues?.get(2)?.startsWith("6e", ignoreCase = true) == true

    /** Allow a decoder trial for AVC streams whose HLS rate is reported around 62 fps. */
    fun capabilityFrameRate(value: String?, width: Int, height: Int, fps: Float): Float? {
        if (width !in 1..1920 || height !in 1..1080 || !(fps > 60f && fps <= 62.5f)) return null
        val profile = value?.let(codec::matchEntire)?.groupValues?.get(2)?.take(2)?.lowercase()
        return 30f.takeIf { profile in setOf("42", "4d", "64") }
    }

    fun boundedCodec(value: String?, width: Int, height: Int, fps: Float): String? {
        if (width !in 1..1920 || height !in 1..1080 || !fps.isFinite() || fps <= 0 || fps > 30.01f) return null
        val match = codec.matchEntire(value ?: return null) ?: return null
        // Level adjustment applies to Baseline/Main/High only.
        if (match.groupValues[2].take(2).lowercase() !in setOf("42", "4d", "64")) return null
        val level = if (width <= 1280 && height <= 720) 31 else 40
        if (match.groupValues[3].toInt(16) <= level) return null
        return match.groupValues[1] + "." + match.groupValues[2] + level.toString(16).padStart(2, '0')
    }
}
