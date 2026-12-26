package app.filmmerkezi.tv.tv

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.core.graphics.PathParser
import org.jsoup.Jsoup
import org.jsoup.parser.Parser

internal object LiveLogos {
    fun vectorLogo(bytes: ByteArray): Bitmap? {
        if (bytes.size > 24 * 1024) return null
        val svg = Jsoup.parse(bytes.toString(Charsets.UTF_8), "", Parser.xmlParser())
            .selectFirst("svg") ?: return null
        val bounds = svg.attr("viewBox").trim().split(Regex("\\s+")).mapNotNull(String::toFloatOrNull)
        if (bounds.size != 4 || bounds.any { !it.isFinite() } || bounds[2] !in 1f..4096f || bounds[3] !in 1f..4096f) return null
        val paths = svg.select("path[d][fill]")
        if (paths.isEmpty() || paths.size > 20) return null
        val scale = 144 / maxOf(bounds[2], bounds[3])
        val bitmap = Bitmap.createBitmap((bounds[2] * scale).toInt().coerceAtLeast(1),
            (bounds[3] * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(scale, scale)
        canvas.translate(-bounds[0], -bounds[1])
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        for (path in paths) {
            val commands = path.attr("d")
            val color = path.attr("fill")
            if (!color.matches(Regex("#[a-fA-F0-9]{6}")) || commands.length > 5000) return null
            paint.color = Color.parseColor(color)
            canvas.drawPath(PathParser.createPathFromPathData(commands) ?: return null, paint)
        }
        return bitmap
    }
}