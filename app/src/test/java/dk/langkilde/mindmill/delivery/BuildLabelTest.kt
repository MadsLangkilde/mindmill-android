package dk.langkilde.mindmill.delivery

import dk.langkilde.mindmill.remote.jsonOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class BuildLabelTest {
    private val zone = ZoneId.of("Europe/Copenhagen")
    private fun seconds(s: String) = LocalDateTime.parse(s).atZone(zone).toInstant().epochSecond.toDouble()
    private val now = LocalDateTime.parse("2026-12-01T16:00:00").atZone(zone).toInstant()
    private fun label(number: Int?, created: String?) = BuildLabel.of(number, created?.let(::seconds), now, zone)

    @Test fun aBuildIsNamedByItsNumberAndWhenItWasMade() {
        assertEquals("Build 12 · today 14:32", label(12, "2026-12-01T14:32:00"))
        assertEquals("Build 11 · 30 Nov 09:05", label(11, "2026-11-30T09:05:00"))
        assertEquals("Build 3 · 1 Dec 2025 14:32", label(3, "2025-12-01T14:32:00"))
        assertEquals("today 14:32", label(null, "2026-12-01T14:32:00"))
        assertEquals("Build 4", label(4, null))
        assertNull(label(null, null))
    }

    @Test fun theNumberComesFromTheMacAndStaysWhenTheEventLeavesItOut() {
        val d = Delivery.parse(jsonOf("id" to "d1", "kind" to "apk", "target" to "android", "title" to "App", "number" to 7, "created" to 1.0))!!
        assertEquals(7, d.number)
        assertNull(Delivery.parse(jsonOf("id" to "d2", "kind" to "apk"))!!.number)
    }

    @Test fun theReviewSaysWhatToDo() {
        assertEquals("Review build 12", BuildLabel.reviewTitle(12))
        assertEquals("Review this version", BuildLabel.reviewTitle(null))
        val all = listOf("approve", "pause", "change")
        assertEquals(
            "Install it and try it, then Approve to tell the session this version is good, or Ask for a change to send it " +
                "back to work with your note. Pause stops it from going on.",
            BuildLabel.reviewHint("apk", all, factory = false),
        )
        assertEquals(
            "Open it and try it, then Approve to tell the factory this version is good.",
            BuildLabel.reviewHint("preview", listOf("approve"), factory = true),
        )
        assertEquals("Try it.", BuildLabel.reviewHint(null, emptyList(), factory = false))
    }
}
