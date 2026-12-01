package dk.langkilde.mindmill.remote

import kotlinx.serialization.json.JsonObject
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * How much of the plan's usage limits is used (`usage.get`, `usage.changed`), as Claude Code reported it with its last
 * turn, and whether a limit is reached: while [limited], nothing can be sent to a session.
 */
data class Usage(
    val brain: String,
    val limited: Boolean,
    val limit: Limit?,
    /** When it was reported, in seconds since 1970. */
    val checked: Double?,
    val windows: List<Window>,
) {
    /** [text] is a sentence to show as is; sessions it stopped carry on at [resumeAt] (seconds since 1970). */
    data class Limit(val title: String?, val text: String, val resetsAt: Double?, val resumeAt: Double?) {
        /** When messages can be sent again. */
        val until: Double? get() = resetsAt ?: resumeAt
    }

    /** One limit window (5-hour, weekly…): how full in percent, and when it resets. */
    data class Window(val id: String, val title: String, val percent: Int?, val resetsAt: Double?, val status: String) {
        val nearlyFull: Boolean get() = status == "rejected" || (percent ?: 0) >= 90
    }

    /**
     * The limit banner's heading and the sentences after it. The Mac's text usually opens with the heading ("Claude's
     * 5-hour limit is reached. Stopped sessions carry on…"), so it is split there instead of said twice.
     */
    fun banner(): Pair<String, String>? {
        val l = limit ?: return null
        val text = l.text.trim()
        val first = text.substringBefore(". ", missingDelimiterValue = text).removeSuffix(".")
        if (first.endsWith("is reached", ignoreCase = true)) return first to text.substring(first.length).removePrefix(".").trim()
        val heading = l.title?.let { "$brain's ${it.replaceFirstChar(Char::lowercaseChar)} limit is reached" } ?: "$brain's limit is reached"
        return heading to text
    }

    /** The line above every message box while a limit holds; null while sending works. */
    fun lockLine(now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String? {
        if (!limited) return null
        val at = limit?.until ?: return "You can send again when the limit resets."
        return "You can send again when the limit resets at ${TimeText.at(at, now, zone)}."
    }

    companion object {
        fun parse(o: JsonObject): Usage = Usage(
            brain = o.string("brain")?.takeIf { it.isNotBlank() } ?: "Claude",
            limited = o.bool("limited") == true,
            limit = o.obj("limit")?.let { l ->
                Limit(l.string("title")?.takeIf { it.isNotBlank() }, l.string("text").orEmpty(), l.double("resetsAt"), l.double("resumeAt"))
            },
            checked = o.double("checked"),
            windows = o.objects("windows").mapNotNull { w ->
                val id = w.string("id") ?: return@mapNotNull null
                Window(id, w.string("title") ?: id, w.double("percent")?.roundToInt(), w.double("resetsAt"), w.string("status") ?: "allowed")
            },
        )
    }
}

/** A moment as the Mac words it in limits: "14:32" today, "Tue 14:32" within the week around now, else "3 Dec 14:32". */
object TimeText {
    fun at(seconds: Double, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String {
        val t = Instant.ofEpochMilli((seconds * 1000).toLong())
        val day = t.atZone(zone).toLocalDate()
        val pattern = when {
            day == now.atZone(zone).toLocalDate() -> "HH:mm"
            Duration.between(now, t).abs() < Duration.ofDays(6) -> "EEE HH:mm"
            else -> "d MMM HH:mm"
        }
        return DateTimeFormatter.ofPattern(pattern, Locale.UK).format(t.atZone(zone))
    }
}
