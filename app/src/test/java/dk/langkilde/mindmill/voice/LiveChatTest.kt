package dk.langkilde.mindmill.voice

import dk.langkilde.mindmill.remote.ChatItem
import dk.langkilde.mindmill.remote.RemoteException
import dk.langkilde.mindmill.remote.Sender
import dk.langkilde.mindmill.remote.bool
import dk.langkilde.mindmill.remote.int
import dk.langkilde.mindmill.remote.jsonOf
import dk.langkilde.mindmill.remote.string
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import kotlin.random.Random

class LiveChatTest {
    private class Fx : LiveEffects {
        val log = mutableListOf<String>()
        val spoken = mutableListOf<Pair<String, String>>()
        val sent = mutableListOf<String>()
        val notes = mutableListOf<String>()
        var timer: Long? = null
        var confirm: Long? = null
        var stops = 0
        override fun startListening() { log += "listen" }
        override fun stopListening() { log += "stopListening" }
        override fun speak(text: String, utteranceId: String) { spoken += utteranceId to text }
        override fun stopSpeaking() { log += "stopSpeaking" }
        override fun startBargeInWatch(strict: Boolean) { log += if (strict) "watch:strict" else "watch" }
        override fun stopBargeInWatch() { log += "unwatch" }
        override fun send(text: String) { sent += text }
        override fun stopSession() { stops++ }
        override fun startSendTimer(ms: Long) { timer = ms }
        override fun cancelSendTimer() { timer = null }
        override fun startConfirmTimer(ms: Long) { confirm = ms }
        override fun cancelConfirmTimer() { confirm = null }
        override fun note(text: String) { notes += text }
    }

    /** Says [text] and pauses long enough for it to go. */
    private fun LiveChatMachine.say(fx: Fx, vararg text: String) {
        text.forEach { partial(it); heard(it) }
        assertTrue("the pause timer runs", fx.timer != null)
        fx.timer = null
        pauseOver()
    }

    private fun LiveChatMachine.finishSpeaking(fx: Fx) = fx.spoken.toList().forEach { utteranceDone(it.first) }

    private fun texts(fx: Fx, from: Int = 0) = fx.spoken.drop(from).map { it.second }

    @Test fun collectsWhatIsSaidUntilAPauseThenSendsItAndAcknowledges() {
        val fx = Fx()
        val m = LiveChatMachine(fx, Acknowledgements(Random(1)))
        m.start()
        assertEquals(LivePhase.LISTENING, m.phase)
        m.partial("what needs")
        m.heard("  what needs me ")
        assertTrue("nothing goes after one short pause", fx.sent.isEmpty())
        assertEquals(LiveChatMachine.PAUSE_MS, fx.timer)
        m.partial("today")
        assertEquals("talking again holds the send", null, fx.timer)
        m.heard("today")
        assertEquals("what needs me today", m.draft)
        m.pauseOver()
        assertEquals(listOf("what needs me today"), fx.sent)
        assertEquals("", m.draft)
        assertTrue(m.working)
        assertEquals(LivePhase.SPEAKING, m.phase)
        val ack = fx.spoken.single()
        assertTrue(ack.second in Acknowledgements.PHRASES.getValue(LiveLanguage.EN))
        assertEquals("the acknowledgement shows in the chat too", listOf(ack.second), fx.notes)
        assertTrue("the recogniser is off while the phone talks", "stopListening" in fx.log)

        fx.log.clear()
        m.utteranceDone(ack.first)
        assertEquals("it listens while Claude works", LivePhase.WAITING, m.phase)
        assertEquals(listOf("unwatch", "listen"), fx.log)

        m.reply("Two things need you.")
        assertEquals(LivePhase.SPEAKING, m.phase)
        assertEquals("replies are in the chat already", 1, fx.notes.size)
        m.sessionWorking(false)
        assertEquals("still speaking", LivePhase.SPEAKING, m.phase)
        m.utteranceDone(fx.spoken[1].first)
        assertEquals(LivePhase.LISTENING, m.phase)
        assertFalse(m.working)
    }

    @Test fun whatIsSaidWhileTheSessionWorksIsSentAndSaidToWaitAndRepliesWaitForTheUser() {
        val fx = Fx()
        val m = LiveChatMachine(fx, Acknowledgements(Random(2)))
        m.start()
        m.say(fx, "Fix the login bug")
        m.finishSpeaking(fx)
        assertEquals(LivePhase.WAITING, m.phase)

        m.partial("and also")
        m.reply("I found the bug.")
        assertEquals("a reply doesn't cut the user off", 1, fx.spoken.size)
        m.heard("and also check the logout")
        m.pauseOver()
        assertEquals(listOf("Fix the login bug", "and also check the logout"), fx.sent)
        assertTrue("it says the new one waits", fx.spoken[1].second in Acknowledgements.WAITING.getValue(LiveLanguage.EN))
        assertEquals("the held reply follows", "I found the bug.", fx.spoken[2].second)
        assertTrue(m.working)
    }

    @Test fun aTurnSomeoneElseStartedMakesItWaitAndItsReplyIsRead() {
        val fx = Fx()
        val m = LiveChatMachine(fx)
        m.start()
        m.sessionWorking(true)
        assertEquals(LivePhase.WAITING, m.phase)
        m.reply("The API session finished.")
        assertEquals(listOf("The API session finished."), texts(fx))
        m.sessionWorking(false)
        m.finishSpeaking(fx)
        assertEquals(LivePhase.LISTENING, m.phase)
        m.reply("Another session is done too.")
        assertEquals("replies are read while nothing was asked as well", "Another session is done too.", fx.spoken.last().second)
    }

    @Test fun repliesQueueAfterWhatIsBeingSaidAndNeverCutItOff() {
        val fx = Fx()
        val m = LiveChatMachine(fx, Acknowledgements(Random(3)))
        m.start()
        m.say(fx, "two things")
        m.reply("Answer one. It has two sentences.")
        m.reply("Answer two.")
        assertEquals(listOf("Answer one.", "It has two sentences.", "Answer two."), texts(fx, 1))
        assertFalse("stopSpeaking" in fx.log)
        assertEquals(4, m.queued)
    }

    @Test fun sayingStopWhileTheSessionWorksStopsIt() {
        val fx = Fx()
        val m = LiveChatMachine(fx)
        m.start()
        m.say(fx, "Refactor everything")
        m.finishSpeaking(fx)
        m.heard("Stop!")
        assertEquals(1, fx.stops)
        assertTrue("stop isn't sent as a message", fx.sent == listOf("Refactor everything"))
        assertEquals(LivePhrases.stopped(LiveLanguage.EN), fx.spoken.last().second)
        assertEquals(LivePhrases.stopped(LiveLanguage.EN), fx.notes.last())
        m.reply("the rest of the stopped work")
        assertEquals("nothing more of the stopped turn is said", LivePhrases.stopped(LiveLanguage.EN), fx.spoken.last().second)
        m.finishSpeaking(fx)
        assertEquals(LivePhase.LISTENING, m.phase)
        m.heard("stop")
        assertEquals("stop with nothing running does nothing", 1, fx.stops)
        assertEquals(null, fx.timer)
        m.sessionWorking(false)
        m.reply("Something new.")
        assertEquals("once the session is idle, replies are read again", "Something new.", fx.spoken.last().second)
    }

    @Test fun stopCommandsAreWholeUtterances() {
        listOf("Stop", "stop it.", "Hold op", "annuller", "Mindmill, stop", "cancel that").forEach {
            assertTrue(it, StopCommand.matches(it))
        }
        listOf("stop the build after the tests", "don't stop", "cancel the meeting").forEach {
            assertFalse(it, StopCommand.matches(it))
        }
    }

    @Test fun aSoundOverAReplyIsABargeInOnlyWhenWordsFollow() {
        val fx = Fx()
        val m = LiveChatMachine(fx, Acknowledgements(Random(4)))
        m.start()
        m.heard(" ")
        assertEquals(null, fx.timer)
        m.say(fx, "hi")
        m.finishSpeaking(fx)
        m.reply("A long answer. With two sentences.")
        fx.log.clear()
        m.soundWhileSpeaking()
        assertEquals(listOf("stopSpeaking", "unwatch", "listen"), fx.log)
        assertEquals(LiveChatMachine.CONFIRM_MS, fx.confirm)
        assertTrue(m.checkingBargeIn)
        assertEquals("it listens, the session still works", LivePhase.WAITING, m.phase)
        val before = fx.spoken.size
        m.reply("Another reply.")
        assertEquals("nothing is said while it checks", before, fx.spoken.size)

        m.partial("wait")
        assertEquals("words: the user is talking", null, fx.confirm)
        assertFalse(m.checkingBargeIn)
        m.heard("wait, use the other branch")
        m.pauseOver()
        assertEquals(listOf("hi", "wait, use the other branch"), fx.sent)
        val after = texts(fx, before)
        assertTrue(after[0] in Acknowledgements.WAITING.getValue(LiveLanguage.EN))
        assertEquals("a reply that came meanwhile is still read", "Another reply.", after[1])
        assertEquals("the rest of the cut reply is left to the chat", 1, fx.spoken.count { it.second == "With two sentences." })
        m.reply("New answer.")
        assertEquals("later replies are read as usual", "New answer.", fx.spoken.last().second)
    }

    @Test fun aSoundThatIsNotTheUserGoesOnFromTheStartOfTheCutSentence() {
        val fx = Fx()
        val m = LiveChatMachine(fx, Acknowledgements(Random(5)))
        m.start()
        m.say(fx, "hi")
        m.finishSpeaking(fx)
        m.reply("One. Two. Three.")
        val one = fx.spoken.first { it.second == "One." }
        m.utteranceDone(one.first)
        fx.log.clear()
        m.soundWhileSpeaking()
        val before = fx.spoken.size
        m.confirmOver()
        assertEquals("the cut sentence again, then the rest", listOf("Two.", "Three."), texts(fx, before))
        assertEquals(LivePhase.SPEAKING, m.phase)
        assertTrue("the recogniser stops again", "stopListening" in fx.log)
        assertTrue("watching harder after a false alarm", "watch:strict" in fx.log)

        fx.log.clear()
        m.soundWhileSpeaking()
        m.heardNothing()
        assertEquals("silence from the recogniser ends the check early too", listOf("Two.", "Three.", "Two.", "Three."), texts(fx, before))
        assertFalse("after two false alarms it stops watching for this stretch", fx.log.any { it.startsWith("watch") })

        m.finishSpeaking(fx)
        assertEquals(LivePhase.WAITING, m.phase)
        fx.log.clear()
        m.reply("Fresh.")
        assertTrue("the next stretch is watched as usual", "watch" in fx.log)
    }

    @Test fun theStopButtonStopsReadingAndLaterRepliesAreStillRead() {
        val fx = Fx()
        val m = LiveChatMachine(fx)
        m.start()
        m.say(fx, "what's new")
        assertEquals("ack", fx.spoken.single().first.substringBefore(":"))
        m.stopSpeaking()
        assertEquals(LivePhase.WAITING, m.phase)
        m.reply("Three things changed today.")
        assertEquals("Three things changed today.", fx.spoken.last().second)
    }

    @Test fun losingTheAudioPausesAndResumesWithoutDroppingAnything() {
        val fx = Fx()
        val m = LiveChatMachine(fx)
        m.start()
        m.say(fx, "hi")
        m.finishSpeaking(fx)
        m.reply("First. Second.")
        m.pause()
        assertEquals(LivePhase.PAUSED, m.phase)
        assertTrue("stopSpeaking" in fx.log)
        m.reply("Third.")
        val before = fx.spoken.size
        m.resume()
        assertEquals(listOf("First.", "Second.", "Third."), texts(fx, before))
        assertEquals(LivePhase.SPEAKING, m.phase)

        m.finishSpeaking(fx)
        m.partial("and")
        m.heard("and the tests")
        m.pause()
        assertEquals("what was heard is kept", "and the tests", m.draft)
        m.resume()
        assertEquals("and it goes after the pause", LiveChatMachine.PAUSE_MS, fx.timer)
    }

    @Test fun theSendButtonSendsAtOnceWithTheWordsStillComingIn() {
        val fx = Fx()
        val m = LiveChatMachine(fx)
        m.start()
        m.heard("open the")
        m.partial("backlog")
        m.sendNow("backlog")
        assertEquals(listOf("open the backlog"), fx.sent)
        assertEquals(null, fx.timer)
    }

    @Test fun aFailedSendSaysSoAndListensAgain() {
        val fx = Fx()
        val m = LiveChatMachine(fx)
        m.start()
        m.say(fx, "hi")
        m.failed("That wasn't sent.")
        assertEquals("That wasn't sent.", fx.notes.last())
        m.sessionWorking(false)
        m.finishSpeaking(fx)
        assertEquals(LivePhase.LISTENING, m.phase)
        assertFalse(m.working)
        m.giveBack("hi")
        assertEquals("a message that never reached a session comes back to send again", "hi", m.draft)
        m.end()
        assertEquals(LivePhase.IDLE, m.phase)
    }

    @Test fun acknowledgementsNeverRepeatInARowAndFollowTheLanguage() {
        val acks = Acknowledgements(Random(7))
        var last = ""
        repeat(200) {
            val next = acks.next(LiveLanguage.DA)
            assertNotEquals(last, next)
            assertTrue(next in Acknowledgements.PHRASES.getValue(LiveLanguage.DA))
            last = next
        }
        assertTrue(acks.waiting(LiveLanguage.DA) in Acknowledgements.WAITING.getValue(LiveLanguage.DA))
        assertEquals(LiveLanguage.DA, LiveLanguage.of("da-DK"))
        assertEquals(LiveLanguage.EN, LiveLanguage.of("en-US", Locale.forLanguageTag("da-DK")))
        assertEquals(LiveLanguage.DA, LiveLanguage.of("auto", Locale.forLanguageTag("da-DK")))
        assertEquals(LiveLanguage.EN, LiveLanguage.of(null, Locale.US))
    }

    @Test fun repliesAreReadWithoutMarkdownAndOptionsBriefly() {
        val reply = """
            ## Today
            You have **two** things: a [review](https://x.y/z) and `kb` facts.

            | a | b |
            |---|---|
            | 1 | 2 |

            ```kotlin
            val x = 1
            ```
            - First item
            - Second item

            ```choices
            Do the review (Recommended)
            Later
            Skip it
            ```
        """.trimIndent()
        assertEquals(
            "Today. You have two things: a review and kb facts. First item. Second item. Options: Do the review, Later or Skip it.",
            SpokenText.of(reply, LiveLanguage.EN),
        )
        assertEquals("Muligheder: Ja eller Nej.", SpokenText.options(listOf("Ja", "Nej"), LiveLanguage.DA))
        val long = (1..40).joinToString(" ") { "Sentence number $it is here." }
        val said = SpokenText.of(long, LiveLanguage.EN, limit = 200)
        assertTrue(said.length < 260)
        assertTrue(said.endsWith("The rest is in the chat."))
    }

    @Test fun repliesAreSpokenSentenceBySentence() {
        assertEquals(listOf("One.", "Two?", "Three!", "Four…", "Five"), SpokenText.sentences("One. Two?  Three! Four… Five"))
        assertEquals(listOf("Version 1.2 is out."), SpokenText.sentences("Version 1.2 is out."))
        assertEquals("About the message from Overview:", LivePhrases.about(listOf("Overview"), LiveLanguage.EN))
        assertEquals("About the messages from Mindmill and Session “API”:", LivePhrases.about(listOf("Mindmill", "Session “API”"), LiveLanguage.EN))
        assertEquals("Om beskeden fra Overview:", LivePhrases.about(listOf("Overview"), LiveLanguage.DA))
    }

    @Test fun followsEveryReplyInOrderAndSaysWhoElseAMessageWasFrom() {
        fun u(t: String, from: Sender? = null) = ChatItem("user", t, from = from)
        fun a(t: String) = ChatItem("assistant", t)
        val f = ReplyFollower()
        val before = listOf(u("old"), a("old answer"))
        f.start(before.size)
        assertTrue("history isn't read", f.follow(before).isEmpty())
        val first = before + u("Fix login") + u("and logout") + ChatItem("tool", "Read\tx") + a("Fixed login.")
        assertEquals(listOf(ReplyFollower.Reply(a("Fixed login."))), f.follow(first))
        val api = Sender("Session “API”", "session")
        val more = first + a("Logout too.") + u("Endpoint done.", api) + ChatItem("error", "Failed: no network") + u("me too") + a("Both noted.")
        val replies = f.follow(more)
        assertEquals(listOf("Logout too.", "Failed: no network", "Both noted."), replies.map { it.item.text })
        assertEquals("an answer to another session's message says so", listOf(api), replies[1].about)
        assertTrue("one the user asked too doesn't", replies[2].about.isEmpty())
        val voice = ChatItem("assistant", "I passed it on.", from = Sender("Voice", "voice"), spoken = true)
        assertTrue("what live voice said isn't Claude's reply", f.follow(more + voice).isEmpty())
        assertTrue(f.following)
        f.reset()
        assertFalse(f.following)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class LiveChatInSessionTest {
    private class Mac {
        val items = mutableListOf<JsonObject>()
        var busy = false
        var queued = 0
        var failSends = false
        var gate: CompletableDeferred<Unit>? = null
        val sent = mutableListOf<String>()

        fun user(text: String) { items += jsonOf("role" to "user", "text" to text) }
        fun claude(text: String) { items += jsonOf("role" to "assistant", "text" to text) }

        suspend fun call(method: String, p: JsonObject): JsonObject = when (method) {
            "session.get" -> {
                val since = p.int("since") ?: 0
                jsonOf(
                    "session" to jsonOf("id" to "s1", "busy" to busy, "queued" to queued, "state" to if (busy) "working" else "waiting"),
                    "items" to items.drop(since), "count" to items.size,
                )
            }
            "session.send" -> {
                gate?.await()
                if (failSends) throw RemoteException("failed", "The Mac went away.")
                val text = p.string("text")!!
                sent += text
                if (busy) queued++
                items += jsonOf("role" to "user", "text" to text, "spoken" to p.bool("spoken"))
                busy = true
                jsonOf("sent" to true)
            }
            else -> jsonOf()
        }
    }

    private class Phone : KeylessDevice {
        override var events: DeviceEvents? = null
        val spoken = mutableListOf<Pair<String, String>>()
        val log = mutableListOf<String>()
        override fun configure(rate: Float, locale: Locale, voiceHint: String?) = Unit
        override fun startListening() { log += "listen" }
        override fun stopListening() { log += "stopListen" }
        override fun speak(text: String, utteranceId: String) { spoken += utteranceId to text }
        override fun stopSpeaking() { log += "stopSpeak" }
        override fun startBargeInWatch(strict: Boolean) { log += "watch" }
        override fun stopBargeInWatch() { log += "unwatch" }
        override fun begin() = Unit
        override fun finish() = Unit

        fun say(text: String) {
            events!!.partial(text)
            events!!.heard(text)
        }

        fun finishSpeaking() = spoken.toList().forEach { events!!.utteranceDone(it.first) }
    }

    @Test fun whatIsSaidShowsInTheChatAtOnceAndEveryReplyIsReadInOrder() = runTest(UnconfinedTestDispatcher()) {
        val mac = Mac().apply { user("hi"); claude("Hello.") }
        val phone = Phone()
        val live = LiveChat(mac::call, phone, this)
        val pane = live.chats.acquire("s1")
        live.startInSession("s1")
        assertEquals(LivePhase.LISTENING, live.ui.value.phase)
        assertEquals(listOf("hi", "Hello."), pane.log.items.map { it.text })
        assertTrue("history isn't read out", phone.spoken.isEmpty())

        val gate = CompletableDeferred<Unit>()
        mac.gate = gate
        phone.say("Fix the login bug")
        advanceTimeBy(LiveChatMachine.PAUSE_MS + 1)
        val shown = pane.log.items
        assertEquals("Fix the login bug", shown[2].text)
        assertTrue("it shows at once, on its way", shown[2].pending && shown[2].spoken)
        assertTrue("the acknowledgement shows after it, on the phone only", shown[3].local && shown[3].text in Acknowledgements.PHRASES.getValue(LiveLanguage.EN))
        mac.gate = null
        gate.complete(Unit)
        runCurrent()
        val confirmed = pane.log.items
        assertEquals(listOf("hi", "Hello.", "Fix the login bug"), pane.log.confirmedItems.map { it.text })
        assertFalse(confirmed[2].pending)
        assertTrue(confirmed[3].local)
        assertEquals(listOf("Fix the login bug"), mac.sent)
        phone.finishSpeaking()
        assertEquals(LivePhase.WAITING, live.ui.value.phase)
        assertTrue(live.ui.value.working)

        phone.say("and check the logout")
        advanceTimeBy(LiveChatMachine.PAUSE_MS + 1)
        assertEquals("sent at once; the Mac keeps it for after the turn", 2, mac.sent.size)
        assertEquals(1, pane.log.queued)
        assertTrue(phone.spoken.last().second in Acknowledgements.WAITING.getValue(LiveLanguage.EN))
        phone.finishSpeaking()

        val from = phone.spoken.size
        mac.claude("Fixed the login.")
        mac.items += jsonOf("role" to "tool", "text" to "Read\tLogout.kt")
        mac.claude("The logout works too.")
        mac.user("✉ API (lead)\nThe endpoint is done.")
        mac.claude("Good, the API is ready.")
        mac.busy = false
        mac.queued = 0
        live.onSessionChanged("s1")
        runCurrent()
        assertEquals(
            listOf("Fixed the login.", "The logout works too.", "About the message from Session “API” (lead): Good, the API is ready."),
            phone.spoken.drop(from).map { it.second },
        )
        assertFalse("nothing was cut off", "stopSpeak" in phone.log)
        val crew = pane.log.items.single { it.from != null }
        assertEquals(Sender("Session “API” (lead)", "session"), crew.from)
        assertEquals("The endpoint is done.", crew.body)
        phone.finishSpeaking()
        assertEquals(LivePhase.LISTENING, live.ui.value.phase)
        live.end()
        live.chats.release("s1")
    }

    @Test fun anUtteranceThatFailsStaysInTheChatToSendAgain() = runTest(UnconfinedTestDispatcher()) {
        val mac = Mac().apply { claude("Hi.") }
        val phone = Phone()
        val live = LiveChat(mac::call, phone, this)
        val pane = live.chats.acquire("s1")
        live.startInSession("s1")
        mac.failSends = true
        phone.say("Ship it")
        advanceTimeBy(LiveChatMachine.PAUSE_MS + 1)
        val failed = pane.log.items.single { it.role == "user" }
        assertEquals("Ship it", failed.text)
        assertTrue(failed.failed)
        assertTrue(live.ui.value.notice!!.startsWith("Not sent"))
        assertTrue(pane.log.items.any { it.local && it.text == LivePhrases.notSent(LiveLanguage.EN) })
        assertTrue(phone.spoken.any { it.second == LivePhrases.notSent(LiveLanguage.EN) })
        assertFalse(phone.spoken.any { it.second == LivePhrases.noAnswer(LiveLanguage.EN) })
        assertFalse(live.ui.value.working)

        mac.failSends = false
        pane.resend(failed.key!!)
        assertEquals(listOf("Ship it"), mac.sent)
        assertFalse(pane.log.items.any { it.failed || it.pending })
        assertEquals("the notes stay after it", listOf("Hi.", "Ship it"), pane.log.items.filter { !it.local }.map { it.text })
        live.end()
        live.chats.release("s1")
    }
}
