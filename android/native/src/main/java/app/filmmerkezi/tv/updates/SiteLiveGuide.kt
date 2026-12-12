package app.filmmerkezi.tv.updates

import java.time.OffsetDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup

/** Reads programme fields provided by the broadcaster. Unanchored clock text is ignored. */
internal object SiteLiveGuide {
    private fun date(value: String) = runCatching { OffsetDateTime.parse(value) }.getOrNull()
    private fun clean(value: String, limit: Int) = Jsoup.parse(value).text().take(limit)

    fun parse(html: String, format: String): List<IptvProgram> {
        val page = Jsoup.parse(html)
        return when (format) {
            "broadcast-event" -> {
                val event = page.select("script[type=application/ld+json]").asSequence()
                    .mapNotNull { runCatching { JSONObject(it.data()) }.getOrNull() }
                    .firstOrNull { it.optString("@type") == "BroadcastEvent" && it.optBoolean("isLiveBroadcast") }
                    ?: return emptyList()
                val start = date(event.optString("startDate")) ?: return emptyList()
                val end = date(event.optString("endDate")) ?: return emptyList()
                if (!end.isAfter(start)) return emptyList()
                val clock = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
                val slots = page.select(".schedule .schedule-program").mapNotNull { node ->
                    val time = node.selectFirst(".program-time")?.text()?.replace('.', ':') ?: return@mapNotNull null
                    val slot = runCatching { LocalTime.parse(time, clock) }.getOrNull() ?: return@mapNotNull null
                    val name = node.selectFirst(".program-name")?.text()?.trim()?.take(180).orEmpty()
                    if (name.isBlank()) null else slot to name
                }
                val anchors = slots.indices.filter { slots[it].first == start.toLocalTime() }
                val currentIndex = anchors.singleOrNull() ?: return emptyList()
                val result = mutableListOf(IptvProgram(start.toInstant().toEpochMilli(), end.toInstant().toEpochMilli(),
                    slots[currentIndex].second, clean(event.optString("description"), 600)))
                var slotStart = end
                for (i in (currentIndex + 1) until slots.lastIndex) {
                    if (slots[i].first != slotStart.toLocalTime()) break
                    var slotEnd = slotStart.with(slots[i + 1].first)
                    if (!slotEnd.isAfter(slotStart)) slotEnd = slotEnd.plusDays(1)
                    if (java.time.Duration.between(slotStart, slotEnd).toHours() >= 12) break
                    result += IptvProgram(slotStart.toInstant().toEpochMilli(), slotEnd.toInstant().toEpochMilli(), slots[i].second, "")
                    slotStart = slotEnd
                }
                result
            }
            "dated-schedule" -> {
                val objectPattern = Regex(""""startTime"\s*:\s*"[^"]+"\s*,\s*"endTime"\s*:\s*"[^"]+"(?:\s*,\s*"duration"\s*:\s*\d+)?\s*,\s*"title"\s*:\s*"(?:[^"\\]|\\.){1,600}"(?:\s*,\s*"description"\s*:\s*"(?:[^"\\]|\\.){0,4000}")?""")
                page.select("script").asSequence().map { it.data().trim() }
                    .filter { it.startsWith("self.__next_f.push(") && it.contains("startTime") }
                    .mapNotNull { script ->
                        runCatching {
                            JSONArray(JSONTokener(script.removePrefix("self.__next_f.push(")).nextValue().toString()).optString(1)
                        }.getOrNull()
                    }.flatMap { objectPattern.findAll(it) }.take(512).mapNotNull { m ->
                        val item = runCatching { JSONObject("{${m.value}}") }.getOrNull() ?: return@mapNotNull null
                        val start = date(item.optString("startTime")) ?: return@mapNotNull null
                        val end = date(item.optString("endTime")) ?: return@mapNotNull null
                        val title = clean(item.optString("title"), 180)
                        if (!end.isAfter(start) || title.isBlank()) null else
                            IptvProgram(start.toInstant().toEpochMilli(), end.toInstant().toEpochMilli(),
                                title, clean(item.optString("description"), 600))
                    }.distinctBy { it.start to it.title }.sortedBy { it.start }.toList()
            }
            else -> emptyList()
        }
    }
}
