package app.filmmerkezi.tv.updates

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream

internal class PlaylistImportLimit(val kind: Kind) : IOException("Playlist import limit: $kind") {
    enum class Kind { BYTES, RECORDS, LINE }
}

/** File limits apply to the disk index, not to the smaller in-memory/network parser. */
internal object PlaylistStream {
    const val fileLimit = 64 * 1024 * 1024
    const val cacheLimit = 128 * 1024 * 1024
    const val recordLimit = 250_000
    const val lineLimit = 64 * 1024

    fun lines(source: InputStream, limit: Int, bytesRead: (Long) -> Unit = {}, check: () -> Unit = {}): Sequence<String> = sequence {
        val bounded = object : FilterInputStream(source) {
            var count = 0L
            fun consumed(n: Int): Int {
                if (n > 0) {
                    count += n
                    if (count > limit) throw PlaylistImportLimit(PlaylistImportLimit.Kind.BYTES)
                    bytesRead(count)
                }
                return n
            }
            override fun read(): Int = super.read().also { if (it >= 0) consumed(1) }
            override fun read(b: ByteArray, off: Int, len: Int): Int = consumed(`in`.read(b, off, len))
        }
        val reader = bounded.reader(Charsets.UTF_8)
        val buffer = CharArray(8192)
        val line = StringBuilder()
        var cr = false
        while (true) {
            check()
            val n = reader.read(buffer)
            if (n < 0) break
            for (i in 0 until n) {
                val c = buffer[i]
                if (c == '\n' && cr) { cr = false; continue }
                cr = c == '\r'
                if (c == '\r' || c == '\n') {
                    yield(line.toString()); line.setLength(0)
                } else {
                    if (line.length >= lineLimit) throw PlaylistImportLimit(PlaylistImportLimit.Kind.LINE)
                    line.append(c)
                }
            }
        }
        if (line.isNotEmpty()) yield(line.toString())
    }
}
