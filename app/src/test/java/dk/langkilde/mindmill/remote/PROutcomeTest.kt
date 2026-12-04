package dk.langkilde.mindmill.remote

import dk.langkilde.mindmill.ui.SessionInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PROutcomeTest {
    @Test fun aMergedPullRequestOffersArchiveAndCleanUp() {
        val s = SessionInfo.parse(parseJsonObject(
            """{"id":"a","title":"Fix","space":"build","role":"solo","prOutcome":{"number":12,"state":"merged","base":"main",
               "main":"main","inMain":true,"mine":true,"text":"Pull request #12 was merged into main.","at":1800000000,
               "asks":true,"cleanUp":true,"question":"Archive this session and clean up?","detail":"Clean Up also removes …",
               "url":"https://github.com/o/r/pull/12"}}""",
        )!!)
        val o = s.prOutcome!!
        assertEquals(12, o.number)
        assertTrue(o.merged && o.asks && o.cleanUp)
        assertEquals("Pull request #12 was merged into main.", o.text)
        assertEquals("Archive this session and clean up?", o.question)
        assertEquals("https://github.com/o/r/pull/12", o.url)
        assertNull(o.answer)
    }

    @Test fun anAnsweredOrClosedOneAndOldMacs() {
        val kept = PROutcome.parse(parseJsonObject("""{"number":3,"state":"closed","asks":false,"cleanUp":false,"answer":"keep"}""")!!)!!
        assertFalse(kept.merged || kept.asks || kept.cleanUp)
        assertEquals("keep", kept.answer)
        assertEquals("Archive this session?", kept.question)
        assertNull(SessionInfo.parse(parseJsonObject("""{"id":"b","space":"build"}""")!!).prOutcome)
        assertNull(PROutcome.parse(parseJsonObject("""{"state":"merged"}""")!!))
    }
}
