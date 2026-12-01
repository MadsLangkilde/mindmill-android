package dk.langkilde.mindmill.delivery

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** How a test build is named on Test, so builds of the same app can be told apart, and what its review asks of you. */
object BuildLabel {
    /**
     * "Build 12 · today 14:32", or "Build 12 · 1 Dec 14:32" on another day (with the year when it isn't this one).
     * Without a number only the time; null when there is neither.
     */
    fun of(number: Int?, created: Double?, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String? {
        val time = created?.let { s ->
            val at = Instant.ofEpochMilli((s * 1000).toLong()).atZone(zone)
            val today = now.atZone(zone).toLocalDate()
            val pattern = when {
                at.toLocalDate() == today -> "'today' HH:mm"
                at.year == today.year -> "d MMM HH:mm"
                else -> "d MMM yyyy HH:mm"
            }
            DateTimeFormatter.ofPattern(pattern, Locale.UK).format(at)
        }
        val build = number?.let { "Build $it" }
        return listOfNotNull(build, time).joinToString(" · ").ifEmpty { null }
    }

    /** The review part's heading: which build is reviewed. */
    fun reviewTitle(number: Int?): String = number?.let { "Review build $it" } ?: "Review this version"

    /**
     * What to do with a build waiting for review, in a sentence or two: try it ([kind] apk: install it; null: not known
     * here), then the [actions] it offers. [factory]: a factory made it, else a session.
     */
    fun reviewHint(kind: String?, actions: List<String>, factory: Boolean): String {
        val who = if (factory) "factory" else "session"
        val verdicts = listOfNotNull(
            "Approve to tell the $who this version is good".takeIf { "approve" in actions },
            "Ask for a change to send it back to work with your note".takeIf { "change" in actions },
        )
        val first = when (kind) {
            "apk" -> "Install it and try it"
            null -> "Try it"
            else -> "Open it and try it"
        }
        val sentence = first + (if (verdicts.isEmpty()) "" else ", then " + verdicts.joinToString(", or ")) + "."
        return if ("pause" in actions) "$sentence Pause stops it from going on." else sentence
    }
}
