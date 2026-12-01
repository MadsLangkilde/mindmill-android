package dk.langkilde.mindmill.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

class UsageTest {
    private val zone = ZoneId.of("Europe/Copenhagen")
    private fun at(s: String) = LocalDateTime.parse(s).atZone(zone).toInstant()
    private fun seconds(s: String) = at(s).epochSecond.toDouble()
    private val now = at("2026-12-01T12:00:00")

    private val limited = Usage.parse(parseJsonObject(
        """
        {"brain": "Claude", "limited": true, "checked": ${seconds("2026-12-01T11:58:00")},
         "limit": {"title": "5-hour", "text": "Claude's 5-hour limit is reached. Stopped sessions carry on by themselves when it resets at 14:32.",
                   "resetsAt": ${seconds("2026-12-01T14:32:00")}, "resumeAt": ${seconds("2026-12-01T14:33:00")}, "since": ${seconds("2026-12-01T11:58:00")}},
         "windows": [{"id": "five_hour", "title": "5-hour", "percent": 100, "resetsAt": ${seconds("2026-12-01T14:32:00")}, "status": "rejected"},
                     {"id": "seven_day", "title": "Weekly", "percent": 41.6, "status": "allowed"},
                     {"title": "no id: left out"}]}
        """.trimIndent(),
    )!!)

    @Test fun parsesWhatTheMacReported() {
        assertTrue(limited.limited)
        assertEquals("Claude", limited.brain)
        assertEquals("5-hour", limited.limit?.title)
        assertEquals(seconds("2026-12-01T14:32:00"), limited.limit?.until)
        assertEquals(listOf("five_hour", "seven_day"), limited.windows.map { it.id })
        assertEquals(42, limited.windows[1].percent)
        assertTrue(limited.windows[0].nearlyFull)
        assertFalse(limited.windows[1].nearlyFull)
        assertNull(limited.windows[1].resetsAt)
    }

    @Test fun nothingReportedYetIsNotLimited() {
        val u = Usage.parse(jsonOf("limited" to false, "windows" to emptyList<Any>()))
        assertFalse(u.limited)
        assertNull(u.limit)
        assertTrue(u.windows.isEmpty())
        assertNull(u.lockLine(now, zone))
        assertNull(u.banner())
        assertEquals("Claude", u.brain)
    }

    @Test fun theBannerSaysTheLimitOnceWithTheMacsTextAsIs() {
        assertEquals(
            "Claude's 5-hour limit is reached" to "Stopped sessions carry on by themselves when it resets at 14:32.",
            limited.banner(),
        )
        val limit = limited.limit!!
        val other = limited.copy(limit = limit.copy(text = "Wait for the reset."))
        assertEquals("Claude's 5-hour limit is reached" to "Wait for the reset.", other.banner())
        val untitled = limited.copy(brain = "Gemini", limit = limit.copy(title = null, text = "Try later."))
        assertEquals("Gemini's limit is reached" to "Try later.", untitled.banner())
    }

    @Test fun theMessageBoxSaysWhenItCanSendAgain() {
        assertEquals("You can send again when the limit resets at 14:32.", limited.lockLine(now, zone))
        val noReset = limited.copy(limit = limited.limit!!.copy(resetsAt = null))
        assertEquals("You can send again when the limit resets at 14:33.", noReset.lockLine(now, zone))
        assertEquals("You can send again when the limit resets.", limited.copy(limit = null).lockLine(now, zone))
    }

    @Test fun timesReadAsTheMacWritesThem() {
        assertEquals("14:32", TimeText.at(seconds("2026-12-01T14:32:00"), now, zone))
        assertEquals("Thu 09:00", TimeText.at(seconds("2026-12-03T09:00:00"), now, zone))
        assertEquals("Fri 09:00", TimeText.at(seconds("2026-11-27T09:00:00"), now, zone))
        assertEquals("24 Dec 18:00", TimeText.at(seconds("2026-12-24T18:00:00"), now, zone))
    }
}
