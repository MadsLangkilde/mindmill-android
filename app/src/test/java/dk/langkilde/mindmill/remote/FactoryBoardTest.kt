package dk.langkilde.mindmill.remote

import dk.langkilde.mindmill.ui.Factory
import dk.langkilde.mindmill.ui.SessionInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FactoryBoardTest {
    private val board = FactoryBoard.parse(parseJsonObject(
        """
        {"factory": {"id": "f1", "name": "Pixel", "status": "running", "lanes": {"working": 1, "needsYou": 1, "review": 1, "done": 0}},
         "summary": "Running: 1 of 3 places in use, 1 waits for you, 1 in review.",
         "rules": {"openPRs": true, "completePRs": true, "maxParallel": 3, "delivers": "Opens a pull request and completes it once it's approved."},
         "main": {"branch": "main", "inMain": [], "waiting": [5, 14], "branchOnly": [], "text": "Nothing this factory made is in main yet."},
         "checked": 1764400000,
         "lanes": [
           {"id": "done", "title": "Done", "caption": "Finished: merged, or closed", "count": 0, "cards": [], "empty": "Nothing yet."},
           {"id": "upNext", "title": "Up next", "caption": "What it takes next", "count": 22, "more": 2,
            "cards": [{"workItem": 20, "title": "Next one", "kind": "next", "lane": "upNext", "unassigned": true, "strategy": "Pair"}]},
           {"id": "needsYou", "title": "Needs you", "caption": "Waiting for your answer or OK", "count": 1,
            "cards": [{"workItem": 7, "title": "Glide", "kind": "task", "lane": "needsYou", "session": "s7", "active": true,
                       "waits": {"kind": "question", "question": "q1", "text": "Which easing?", "options": ["Ease out", "Linear"]}}]},
           {"id": "review", "title": "In review", "caption": "Pull request open", "count": 1,
            "cards": [{"workItem": 14, "title": "Chest", "kind": "task", "lane": "review", "active": false, "outcome": "Resolved",
                       "landing": {"state": "pullRequest", "title": "PR #17 open", "detail": "Pull request #17 waits to be merged.",
                                   "main": "main", "inMain": false, "branch": "feature/14-chest",
                                   "pr": {"number": 17, "url": "https://github.com/o/r/pull/17", "state": "open", "base": "main"}}},
                      {"title": "no number: skipped"}]},
           {"id": "working", "title": "Working", "caption": "Sessions building", "count": 1,
            "cards": [{"workItem": 9, "title": "Smooth", "kind": "task", "lane": "working", "busy": true, "bug": true,
                       "landing": {"state": "pullRequest", "title": "PR #16 open", "detail": "x", "main": "main",
                                   "pr": {"number": 16, "state": "open", "base": "feature/1-buttons"}, "after": {"number": 5, "branch": "feature/1-buttons"}}}]}
         ]}
        """.trimIndent(),
    )!!)

    @Test
    fun lanesComeInTheMacsOrderWithTheirCards() {
        assertEquals(FactoryBoard.LANES, board.lanes.map { it.id })
        assertEquals("Pixel", board.name)
        assertEquals(1, board.needsYou)
        assertEquals(2, board.lane("upNext")!!.more)
        assertEquals(listOf(14), board.lane("review")!!.cards.map { it.workItem })
        assertEquals("Opens a pull request and completes it once it's approved.", board.delivers)
        assertEquals(listOf(5, 14), board.main.waiting)
    }

    @Test
    fun aCardSaysWhyItNeedsYouAndWhereItsCodeIs() {
        val q = board.card(7)!!.waits!!
        assertEquals("question", q.kind)
        assertEquals("q1", q.question)
        assertEquals(listOf("Ease out", "Linear"), q.options)
        assertEquals("The factory asks you", q.title)

        val chest = board.card(14)!!
        assertFalse(chest.active)
        val l = chest.landing!!
        assertFalse(l.inMain)
        assertTrue(l.testOwnVersion)
        assertEquals(17, l.prNumber)
        assertEquals("https://github.com/o/r/pull/17", l.prUrl)
        assertEquals("feature/14-chest", l.branch)
        assertEquals(5, board.card(9)!!.landing!!.after)
        assertNull(board.card(9)!!.landing!!.prUrl)

        val next = board.card(20)!!
        assertFalse(next.isTask)
        assertTrue(next.unassigned)
        assertNull(next.landing)
    }

    @Test
    fun theFactoryListAndSessionsSayWhereANeedComesFrom() {
        val f = Factory.parse(parseJsonObject(
            """{"id": "f1", "name": "Pixel", "status": "running", "lanes": {"working": 2, "needsYou": 1}, "mainText": "In main: #3."}""",
        )!!)
        assertEquals(mapOf("working" to 2, "needsYou" to 1), f.lanes)
        assertEquals("In main: #3.", f.mainText)

        val s = SessionInfo.parse(parseJsonObject(
            """{"id": "s7", "title": "#7 Glide", "space": "build", "state": "waiting", "needsYou": true,
               "waitsFor": "Asks: Which easing?", "factory": {"id": "f1", "name": "Pixel", "workItem": 7}}""",
        )!!)
        assertEquals("Asks: Which easing?", s.waitsFor)
        assertEquals("Pixel · #7", s.factoryText)
        assertNull(SessionInfo.parse(parseJsonObject("""{"id": "s1", "title": "Plain"}""")!!).factoryText)
    }
}
