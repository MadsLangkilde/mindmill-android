package dk.langkilde.mindmill.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatLogTest {
    private fun answer(count: Int, vararg items: Pair<String, String>, busy: Boolean = false) = jsonOf(
        "session" to jsonOf("id" to "s1", "title" to "Ask Mindmill", "busy" to busy, "state" to "working"),
        "items" to items.map { (r, t) -> jsonOf("role" to r, "text" to t) },
        "count" to count,
    )

    @Test fun appendsWhatIsNew() {
        val log = ChatLog()
        assertFalse(log.apply(answer(2, "user" to "hi", "assistant" to "hello"), 0))
        assertEquals(2, log.since)
        log.apply(answer(3, "tool" to "ran overview", busy = true), log.since)
        assertEquals(listOf("user", "assistant", "tool"), log.items.map { it.role })
        assertTrue(log.busy)
        assertEquals("Ask Mindmill", log.title)
    }

    @Test fun askForAFullReloadWhenTheSessionShrank() {
        val log = ChatLog()
        log.apply(answer(3, "user" to "a", "assistant" to "b", "user" to "c"), 0)
        assertTrue(log.apply(answer(1), 3))
        assertEquals(3, log.items.size)
        log.apply(answer(1, "status" to "cleared"), 0)
        assertEquals(listOf("cleared"), log.items.map { it.text })
    }

    @Test fun pendingMessageGivesWayToTheMacsCopy() {
        val log = ChatLog()
        log.apply(answer(1, "assistant" to "How can I help?"), 0)
        log.addPending("Start a meeting")
        assertEquals(2, log.items.size)
        assertTrue(log.items.last().pending)
        assertEquals(1, log.since)
        log.apply(answer(2, "user" to "Start a meeting"), log.since)
        assertEquals(2, log.items.size)
        assertFalse(log.items.last().pending)
    }

    @Test fun failedSendDropsThePendingMessage() {
        val log = ChatLog()
        log.addPending("hello")
        log.dropPending("hello")
        assertTrue(log.items.isEmpty())
    }

    @Test fun aFailedMessageStaysMarkedToSendAgainOrRemove() {
        val log = ChatLog()
        log.apply(answer(1, "assistant" to "Hi."), 0)
        val key = log.addPending("Ship it", spoken = true)
        log.failPending(key)
        val failed = log.items.last()
        assertTrue(failed.pending && failed.failed && failed.spoken)
        assertEquals(key, failed.key)
        assertEquals("Ship it" to true, log.retryPending(key))
        assertFalse(log.items.last().failed)
        assertEquals(null, log.retryPending(key + 1))
        log.failPending(key)
        log.dropPending(key)
        assertEquals(listOf("Hi."), log.items.map { it.text })
    }

    @Test fun thePhonesNotesSitAfterWhatWasThereAndFollowAMessageOnItsWay() {
        val log = ChatLog()
        log.apply(answer(1, "assistant" to "Hi."), 0)
        log.note("Listening.")
        val key = log.addPending("Fix it", spoken = true)
        log.note("Got it.")
        assertEquals(listOf("Hi.", "Listening.", "Fix it", "Got it."), log.items.map { it.text })
        assertEquals(listOf(false, true, false, true), log.items.map { it.local })
        assertEquals("the phone's notes aren't the Mac's", listOf("Hi."), log.confirmedItems.map { it.text })

        log.apply(answer(3, "user" to "Fix it", "assistant" to "Fixed."), log.since)
        assertEquals(listOf("Hi.", "Listening.", "Fix it", "Got it.", "Fixed."), log.items.map { it.text })
        assertFalse(log.items.any { it.pending })

        val gone = log.addPending("And this")
        log.note("That wasn't sent.")
        log.dropPending(gone)
        assertEquals("a note stays when its message goes", "That wasn't sent.", log.items.last().text)
        log.reset()
        assertTrue(log.items.isEmpty())
        assertTrue(key > 0)
    }

    @Test fun anEchoIsTheUsersOwnMessageNotOneFromSomeoneElse() {
        val log = ChatLog()
        log.addPending("Done")
        log.apply(jsonOf("items" to listOf(jsonOf("role" to "user", "text" to "Done", "from" to jsonOf("name" to "Ann", "kind" to "person"))), "count" to 1), 0)
        assertEquals(listOf(false, true), log.items.map { it.pending })
        log.apply(jsonOf("items" to listOf(jsonOf("role" to "user", "text" to "Done")), "count" to 2), 1)
        assertEquals(listOf(false, false), log.items.map { it.pending })
    }

    @Test fun countsWhatWaitsForTheTurnUnderWay() {
        val log = ChatLog()
        log.apply(jsonOf("session" to jsonOf("id" to "s1", "busy" to true, "queued" to 2), "items" to emptyList<Any>(), "count" to 0), 0)
        assertEquals(2, log.queued)
        log.apply(answer(0, busy = true), 0)
        assertEquals("an older Mac doesn't say", 0, log.queued)
    }

    @Test fun messagesFromOthersSayWhoSentThem() {
        val sent = ChatItem.parse(jsonOf(
            "role" to "user", "text" to "✉ the overview session\nShip the release.", "body" to "Ship the release.",
            "from" to jsonOf("name" to "Overview", "kind" to "overview"), "spoken" to true,
        ))
        assertEquals(Sender("Overview", "overview"), sent.from)
        assertEquals("Ship the release.", sent.body)
        assertTrue(sent.spoken)

        val person = ChatItem.parse(jsonOf("role" to "user", "text" to "Looks good", "from" to jsonOf("name" to "Ann", "kind" to "person")))
        assertEquals(Sender("Ann", "person"), person.from)
        assertEquals("the text is the body when there is no body", "Looks good", person.body)
        val newer = ChatItem.parse(jsonOf("role" to "user", "text" to "Hi", "from" to jsonOf("name" to "Robot", "kind" to "robot")))
        assertEquals("robot", newer.from?.kind)
        val unnamed = ChatItem.parse(jsonOf("role" to "user", "text" to "Hi", "from" to jsonOf("kind" to "session")))
        assertEquals(null, unnamed.from)
        val voice = ChatItem.parse(jsonOf("role" to "assistant", "text" to "Passed it on.", "from" to jsonOf("name" to "Voice", "kind" to "voice")))
        assertEquals("voice", voice.from?.kind)

        val mine = ChatItem.parse(jsonOf("role" to "user", "text" to "Fix it", "spoken" to true))
        assertEquals(null, mine.from)
        assertTrue(mine.spoken)
        assertEquals("Fix it", mine.body)
    }

    @Test fun olderMacsMarkTheSenderInTheText() {
        fun old(text: String) = ChatItem.parse(jsonOf("role" to "user", "text" to text))
        old("✉ API\nThe endpoint is done.").let {
            assertEquals(Sender("Session “API”", "session"), it.from)
            assertEquals("The endpoint is done.", it.body)
        }
        old("✉ the overview session: Ship it.").let {
            assertEquals(Sender("Overview", "overview"), it.from)
            assertEquals("Ship it.", it.body)
        }
        old("✉ Login (lead): Ready for review.").let {
            assertEquals(Sender("Session “Login” (lead)", "session"), it.from)
            assertEquals("Ready for review.", it.body)
        }
        old("[From the Mindmill app] The tests passed.").let {
            assertEquals(Sender("Mindmill", "app"), it.from)
            assertEquals("The tests passed.", it.body)
        }
        assertEquals(Sender("The command line", "cli"), old("[From the command line] hi").from)
        assertEquals(Sender("The release factory", "factory"), old("✉ the release factory\nShipped").from)
        assertEquals(Sender("The voice conversation", "voice"), old("✉ the voice conversation\nHello").from)
        assertEquals("the user's own words passed on stay theirs", null, old("[From you, via the lead] do it").from)
        assertEquals(null, old("Just a message").from)
        assertEquals(null, old("[From nowhere").from)
        assertEquals("only the user's messages carry the old marker", null,
            ChatItem.parse(jsonOf("role" to "assistant", "text" to "✉ API\nquoted")).from)
    }

    @Test fun behindWhenTheCountDiffers() {
        val log = ChatLog()
        log.apply(answer(1, "user" to "a"), 0)
        assertFalse(log.isBehind(1))
        assertTrue(log.isBehind(2))
        assertTrue(log.isBehind(null))
    }

    @Test fun keepsTheSessionsSuggestions() {
        val log = ChatLog()
        val r = jsonOf(
            "session" to jsonOf("id" to "s1", "state" to "idle"),
            "items" to listOf(jsonOf("role" to "assistant", "text" to "Noted.")),
            "count" to 1,
            "suggestions" to listOf(jsonOf("id" to "acme/inbox/x", "section" to "facts", "title" to "A fact", "reason" to "You said so")),
        )
        log.apply(r, 0)
        assertEquals(listOf("A fact"), log.suggestions.map { it.title })
        log.apply(answer(1), 1)
        assertTrue(log.suggestions.isEmpty())
        log.apply(r, 0)
        log.reset()
        assertTrue(log.suggestions.isEmpty())
    }
}
