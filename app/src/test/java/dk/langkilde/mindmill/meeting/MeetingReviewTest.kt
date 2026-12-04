package dk.langkilde.mindmill.meeting

import dk.langkilde.mindmill.remote.parseJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MeetingReviewTest {
    private val meeting = parseJsonObject(
        """
        {"meeting": "alpha/meetings/2026-12-04-sync", "title": "Sync", "notes": "ship friday", "state": "done", "stage": "review",
         "transcript": [{"time": "10:01", "speaker": "Room", "text": "we should ship on Friday"}],
         "review": {
           "summary": {"id": "summary", "text": "**Context:** release sync.", "accepted": true},
           "parts": [{"id": "part:0", "title": "Release", "text": "Ann owns it.", "accepted": true},
                     {"id": "part:1", "title": "Hiring", "text": "Two roles.", "accepted": false}],
           "proposals": [{"id": "alpha/inbox/20261204-ship", "project": "alpha", "section": "decisions", "title": "Ship on Friday",
                          "summary": "Friday release", "reason": "From the transcript: Ann said so", "fromTranscript": true, "accepted": true},
                         {"id": "alpha/backlog/2026-12-04-crash", "project": "alpha", "section": "backlog", "kind": "bug",
                          "title": "Crash on start", "summary": "", "fromTranscript": false, "accepted": false},
                         {"title": "no id: left out"}],
           "keepTranscript": true, "looking": false, "reply": "1 new suggestion: pricing"}}
        """.trimIndent(),
    )

    @Test fun parsesEverySuggestionWithItsChoice() {
        val r = MeetingReview.parse(meeting)!!
        assertEquals("**Context:** release sync.", r.summary?.text)
        assertEquals(listOf("Release", "Hiring"), r.parts.map { it.title })
        assertEquals(listOf("Decision", "Bug"), r.proposals.map { it.label })
        assertTrue(r.proposals[0].fromTranscript)
        assertNull(r.proposals[1].reason)
        assertEquals(listOf("summary", "part:0", "part:1", "alpha/inbox/20261204-ship", "alpha/backlog/2026-12-04-crash"), r.items)
        assertEquals(3, r.acceptedCount)
        assertEquals("1 new suggestion: pricing", r.reply)
    }

    @Test fun acceptingAndRejectingChangesOnlyThatSuggestion() {
        val r = MeetingReview.parse(meeting)!!
        val rejected = r.with("summary", false).with("part:1", true).with("alpha/backlog/2026-12-04-crash", true)
        assertFalse(rejected.accepted("summary"))
        assertTrue(rejected.accepted("part:1"))
        assertTrue(rejected.accepted("alpha/backlog/2026-12-04-crash"))
        assertTrue(rejected.accepted("alpha/inbox/20261204-ship"))
        assertEquals(4, rejected.acceptedCount)
    }

    @Test fun noReviewOutsideTheReviewStage() {
        assertNull(MeetingReview.parse(parseJsonObject("""{"title": "Sync", "state": "live", "review": null}""")))
        assertNull(MeetingReview.parse(parseJsonObject("""{"title": "Sync", "state": "done"}""")))
    }

    @Test fun anOlderMacsReviewHasNoSuggestedSummary() {
        val r = MeetingReview.parse(parseJsonObject("""{"review": {"summary": null, "parts": [], "proposals": []}}"""))!!
        assertNull(r.summary)
        assertTrue(r.isEmpty)
        assertTrue(r.keepTranscript)
    }

    @Test fun transcriptLinesFromEitherShapeAndFound() {
        val lines = MeetingTranscriptLine.list(meeting)
        assertEquals(listOf(MeetingTranscriptLine("10:01", "Room", "we should ship on Friday")), lines)
        assertEquals(listOf("a", "b"), MeetingTranscriptLine.list(parseJsonObject("""{"transcript": ["a", "b"]}""")).map { it.text })
        assertEquals(1, MeetingTranscriptLine.filter(lines, " friday ").size)
        assertEquals(1, MeetingTranscriptLine.filter(lines, "room").size)
        assertTrue(MeetingTranscriptLine.filter(lines, "pricing").isEmpty())
    }
}
