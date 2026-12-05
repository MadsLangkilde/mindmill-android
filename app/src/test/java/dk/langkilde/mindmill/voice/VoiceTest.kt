package dk.langkilde.mindmill.voice

import dk.langkilde.mindmill.remote.BinaryFrame
import dk.langkilde.mindmill.remote.jsonOf
import dk.langkilde.mindmill.remote.parseJsonObject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

private class RecordingEffects : KeylessEffects {
    val log = mutableListOf<String>()
    val spoken = mutableListOf<Pair<String, String>>()
    val said = mutableListOf<Pair<String, Int>>()
    val notes = mutableListOf<String>()
    var confirm: Long? = null
    override fun startListening() { log += "listen" }
    override fun stopListening() { log += "stopListen" }
    override fun speak(text: String, utteranceId: String) { log += "speak:$text"; spoken += utteranceId to text }
    override fun stopSpeaking() { log += "stopSpeak" }
    override fun startBargeInWatch(strict: Boolean) { log += if (strict) "watch:strict" else "watch" }
    override fun stopBargeInWatch() { log += "unwatch" }
    override fun say(text: String, request: Int) { log += "say:$text"; said += text to request }
    override fun interrupt() { log += "interrupt" }
    override fun startConfirmTimer(ms: Long) { confirm = ms }
    override fun cancelConfirmTimer() { confirm = null }
    override fun note(text: String) { notes += text }
}

class KeylessVoiceMachineTest {
    private val fx = RecordingEffects()
    private val states = mutableListOf<KeylessState>()
    private val m = KeylessVoiceMachine(fx) { states += it }

    private fun texts() = fx.spoken.map { it.second }
    private fun finishSpeaking() = fx.spoken.toList().forEach { m.utteranceDone(it.first) }

    @Test
    fun listensSendsSpeaksAndListensAgain() {
        m.start()
        assertEquals(KeylessState.LISTENING, m.state)
        assertTrue(m.heard("what needs me today"))
        assertEquals(KeylessState.SENDING, m.state)
        assertTrue("say:what needs me today" in fx.log)
        assertEquals("it listens on while the answer comes", "listen", fx.log.last())
        m.turnStarted(0, "t1", false)
        m.sentence("t1", 0, "You have two proposed facts.")
        assertEquals(KeylessState.SPEAKING, m.state)
        assertTrue("watch" in fx.log)
        m.sentence("t1", 1, "And one follow-up.")
        m.done("t1", "You have two proposed facts. And one follow-up.")
        assertEquals(KeylessState.SPEAKING, m.state)
        finishSpeaking()
        assertEquals(KeylessState.LISTENING, m.state)
        assertEquals(
            listOf(KeylessState.LISTENING, KeylessState.SENDING, KeylessState.SPEAKING, KeylessState.LISTENING),
            states,
        )
        assertEquals("unwatch", fx.log[fx.log.lastIndexOf("listen") - 1])
    }

    @Test
    fun startsSpeakingOnTheFirstSentenceBeforeTheTurnIsDone() {
        m.start(); m.heard("hi")
        m.sentence("t1", 0, "Hello.")
        assertEquals(listOf("Hello."), texts())
        m.utteranceDone(fx.spoken[0].first)
        assertEquals("thinking, and listening, until the rest comes", KeylessState.SENDING, m.state)
    }

    @Test
    fun speaksSentencesInOrderEvenWhenTheyArriveOutOfOrder() {
        m.start(); m.heard("tell me")
        m.sentence("t1", 0, "One.")
        m.sentence("t1", 2, "Three.")
        m.sentence("t1", 1, "Two.")
        m.sentence("t1", 3, "Four.")
        assertEquals(listOf("One.", "Two.", "Three.", "Four."), texts())
    }

    @Test
    fun aTurnWithNoSentencesSpeaksTheWholeReply() {
        m.start(); m.heard("x")
        m.done("t1", "Done.")
        assertEquals(listOf("Done."), texts())
        m.utteranceDone(fx.spoken.single().first)
        assertEquals("the voice.say answer is still to come", KeylessState.SENDING, m.state)
        m.turnStarted(0, "t1", false)
        assertEquals(KeylessState.LISTENING, m.state)
    }

    @Test
    fun whatIsSaidWhileAnAnswerIsOnItsWayWaitsItsTurnAndNothingIsCutOff() {
        m.start()
        m.heard("first")
        m.turnStarted(0, "t1", false)
        assertTrue("it listens while the answer comes", m.heard("second"))
        assertEquals(listOf("first" to 0, "second" to 1), fx.said)
        m.turnStarted(1, "t2", true)
        assertEquals(listOf(LivePhrases.next(LiveLanguage.EN)), fx.notes)
        m.sentence("t2", 0, "Two-A.")
        m.sentence("t1", 0, "One-A.")
        m.sentence("t2", 1, "Two-B.")
        assertEquals("the second waits for the first", listOf(LivePhrases.next(LiveLanguage.EN), "One-A."), texts())
        m.done("t2", "Two-A. Two-B.")
        m.done("t1", "One-A.")
        assertEquals(listOf(LivePhrases.next(LiveLanguage.EN), "One-A.", "Two-A.", "Two-B."), texts())
        assertFalse("nothing was cut off", "stopSpeak" in fx.log)
        assertFalse("interrupt" in fx.log)
        finishSpeaking()
        assertEquals(KeylessState.LISTENING, m.state)
    }

    @Test
    fun anOlderMacThatStopsTheAnswerForANewRequestIsFollowed() {
        m.start()
        m.heard("first")
        m.turnStarted(0, "t1", null)
        m.heard("second")
        m.turnStarted(1, "t2", null)
        m.sentence("t1", 0, "Stale.")
        m.sentence("t2", 0, "New.")
        assertEquals(listOf("New."), texts())
        assertTrue(fx.notes.isEmpty())
    }

    @Test
    fun nothingIsSaidOverTheUserWhileTheyTalk() {
        m.start()
        m.heard("hi")
        m.turnStarted(0, "t1", false)
        m.partial("and")
        m.sentence("t1", 0, "Hello.")
        assertTrue(fx.spoken.isEmpty())
        m.heard("and another thing")
        assertEquals(listOf("Hello."), texts())
        assertEquals(listOf("hi", "and another thing"), fx.said.map { it.first })

        m.done("t1", "Hello.")
        finishSpeaking()
        m.turnStarted(1, "t2", true)
        m.partial("um")
        m.sentence("t2", 0, "Second.")
        assertEquals(1, fx.spoken.size)
        m.heardNothing()
        assertEquals("words that came to nothing let it speak", "Second.", texts().last())
    }

    @Test
    fun wordsOverTheReplyAreABargeIn() {
        m.start(); m.heard("read the backlog")
        m.turnStarted(0, "t1", false)
        m.sentence("t1", 0, "First item.")
        m.sentence("t1", 1, "Second item.")
        assertEquals(2, m.queuedUtterances)
        fx.log.clear()
        m.soundWhileSpeaking()
        assertEquals(listOf("stopSpeak", "unwatch", "listen"), fx.log)
        assertEquals(KeylessState.CHECKING, m.state)
        assertEquals(KeylessVoiceMachine.CONFIRM_MS, fx.confirm)
        assertFalse("nothing goes to the Mac until it is sure", "interrupt" in fx.log)
        m.partial("wait")
        assertEquals(null, fx.confirm)
        assertEquals(listOf("stopSpeak", "unwatch", "listen", "interrupt"), fx.log)
        assertEquals(KeylessState.LISTENING, m.state)
        assertEquals(0, m.queuedUtterances)
        m.sentence("t1", 2, "Third item.")
        m.done("t1", "whole")
        assertEquals(2, fx.spoken.size)
        assertTrue(m.heard("wait, only the bugs"))
        m.turnStarted(1, "t2", false)
        m.sentence("t2", 0, "Two bugs.")
        assertEquals("later answers are spoken", "Two bugs.", texts().last())
    }

    @Test
    fun aSoundThatIsNotTheUserGoesOnFromTheStartOfTheCutSentence() {
        m.start(); m.heard("read it")
        m.turnStarted(0, "t1", false)
        m.sentence("t1", 0, "First.")
        m.sentence("t1", 1, "Second.")
        m.utteranceDone(fx.spoken[0].first)
        m.soundWhileSpeaking()
        m.sentence("t1", 2, "Third.")
        assertEquals("nothing is said while it checks", 2, fx.spoken.size)
        fx.log.clear()
        m.confirmOver()
        assertEquals(listOf("First.", "Second.", "Second.", "Third."), texts())
        assertEquals(KeylessState.SPEAKING, m.state)
        assertTrue("stopListen" in fx.log)
        assertTrue("watching harder after a false alarm", "watch:strict" in fx.log)
        assertFalse("interrupt" in fx.log)

        fx.log.clear()
        m.soundWhileSpeaking()
        m.heard("")
        assertEquals(listOf("Second.", "Third."), texts().drop(4))
        assertFalse("after two false alarms it stops watching for this stretch", fx.log.any { it.startsWith("watch") })
        m.done("t1", "First. Second. Third.")
        finishSpeaking()
        assertEquals(KeylessState.LISTENING, m.state)
    }

    @Test
    fun theStopButtonStopsTheAnswerAndWhatWasAskedMeanwhile() {
        m.start(); m.heard("first question")
        m.stopSpeaking()
        assertTrue("interrupt" in fx.log)
        assertEquals(KeylessState.LISTENING, m.state)
        m.heard("second question")
        m.sentence("old", 0, "Stale answer.")
        m.turnStarted(1, "new", false)
        m.sentence("new", 0, "Fresh answer.")
        m.turnStarted(0, "old", false)
        m.sentence("old", 1, "More stale.")
        assertEquals(listOf("Fresh answer."), texts())
    }

    @Test
    fun errorsAreSpokenThenItListensAgain() {
        m.start(); m.heard("x")
        m.announce("The Mac couldn't do that.")
        assertEquals(KeylessState.SPEAKING, m.state)
        m.utteranceDone(fx.spoken.single().first)
        assertEquals(KeylessState.LISTENING, m.state)
    }

    @Test
    fun aFailedRequestIsSaidAndItListensAgain() {
        m.start(); m.heard("x")
        m.sayFailed(0, "The Mac isn't reachable.")
        assertEquals(listOf("The Mac isn't reachable."), texts())
        finishSpeaking()
        assertEquals(KeylessState.LISTENING, m.state)
    }

    @Test
    fun blankRecognitionJustListensAgain() {
        m.start(); fx.log.clear()
        assertFalse(m.heard("  "))
        assertEquals(listOf("listen"), fx.log)
        assertEquals(KeylessState.LISTENING, m.state)
    }

    @Test
    fun losingTheAudioPausesAndResumesFromTheCutSentence() {
        m.start(); m.heard("x"); m.sentence("t", 0, "a")
        m.pause()
        assertEquals(KeylessState.PAUSED, m.state)
        m.sentence("t", 1, "b")
        assertEquals(1, fx.spoken.size)
        m.resume()
        assertEquals(listOf("a", "a", "b"), texts())
        assertEquals(KeylessState.SPEAKING, m.state)
        m.done("t", "a b")
        m.turnStarted(0, "t", false)
        finishSpeaking()
        assertEquals(KeylessState.LISTENING, m.state)
    }
}

class VadTest {
    @Test
    fun quietRoomIsNotSpeechButSustainedVoiceIs() {
        val vad = EnergyVad()
        val quiet = ShortArray(320) { ((it % 7) - 3).toShort() }
        val loud = ShortArray(320) { (if (it % 2 == 0) 6000 else -6000).toShort() }
        repeat(50) { assertFalse(vad.feed(quiet)) }
        var spoke = false
        repeat(12) { spoke = vad.feed(loud) || spoke }
        assertTrue(spoke)
    }

    @Test
    fun aShortClickIsIgnored() {
        val vad = EnergyVad()
        val quiet = ShortArray(320)
        val loud = ShortArray(320) { 8000 }
        repeat(30) { vad.feed(quiet) }
        assertFalse(vad.feed(loud))
        assertFalse(vad.feed(loud))
        repeat(5) { assertFalse(vad.feed(quiet)) }
    }

    @Test
    fun overThePhonesVoiceItTakesLongerAndLouderSpeech() {
        val quiet = ShortArray(320) { ((it % 7) - 3).toShort() }
        val loud = ShortArray(320) { (if (it % 2 == 0) 6000 else -6000).toShort() }
        val soft = ShortArray(320) { (if (it % 2 == 0) 400 else -400).toShort() }
        fun trips(vad: EnergyVad, voice: ShortArray, frames: Int, dipEvery: Int = 0): Boolean {
            repeat(25) { vad.feed(quiet) }
            var spoke = false
            repeat(frames) { i -> spoke = vad.feed(if (dipEvery > 0 && i % dipEvery == dipEvery - 1) quiet else voice) || spoke }
            return spoke
        }
        assertTrue("a short word trips the plain detector", trips(EnergyVad(), loud, 13))
        assertFalse("but not over the phone's voice", trips(EnergyVad.overSpeech(), loud, 13))
        assertTrue("talking, dips between syllables and all, does", trips(EnergyVad.overSpeech(), loud, 25, dipEvery = 4))
        assertFalse("after a false alarm it takes longer", trips(EnergyVad.overSpeech(strict = true), loud, 25, dipEvery = 4))
        assertTrue(trips(EnergyVad.overSpeech(strict = true), loud, 40, dipEvery = 4))
        assertTrue(trips(EnergyVad.overSpeech(), soft, 25))
        assertFalse("and louder", trips(EnergyVad.overSpeech(strict = true), soft, 40))
    }
}

private class FakeRemote(var config: VoiceConfig, var engine: VoiceEngine?) : VoiceRemote {
    val calls = mutableListOf<String>()
    val frames = mutableListOf<BinaryFrame>()
    var forced: Boolean? = null
    var session: String? = null
    var newSession: NewSessionSpec? = null
    var queued: Boolean? = null
    private var turns = 0
    override suspend fun config() = config.also { calls += "config" }
    override suspend fun start(scope: String?, forceKeyless: Boolean, session: String?, newSession: NewSessionSpec?): Pair<String, VoiceEngine?> {
        calls += "start"; forced = forceKeyless; this.session = session; this.newSession = newSession
        return "conv1" to engine
    }
    override suspend fun say(conversation: String, text: String): SayResult {
        calls += "say:$conversation:$text"
        return SayResult("t${++turns}", queued)
    }
    override suspend fun interrupt(conversation: String) { calls += "interrupt:$conversation" }
    override suspend fun end(conversation: String) { calls += "end:$conversation" }
    override fun sendFrame(frame: BinaryFrame): Boolean { frames += frame; return true }
}

private class FakeDevice : KeylessDevice {
    override var events: DeviceEvents? = null
    val log = mutableListOf<String>()
    val spoken = mutableListOf<Pair<String, String>>()
    var rate = 0f
    override fun configure(rate: Float, locale: Locale, voiceHint: String?) { this.rate = rate; log += "configure:${locale.toLanguageTag()}" }
    override fun startListening() { log += "listen" }
    override fun stopListening() { log += "stopListen" }
    override fun speak(text: String, utteranceId: String) { log += "speak:$text"; spoken += utteranceId to text }
    override fun stopSpeaking() { log += "stopSpeak" }
    override fun startBargeInWatch(strict: Boolean) { log += "watch" }
    override fun stopBargeInWatch() { log += "unwatch" }
    override fun begin() { log += "begin" }
    override fun finish() { log += "finish" }
}

private class FakeAudio : ApiAudio {
    val log = mutableListOf<String>()
    var mic: ((ByteArray) -> Unit)? = null
    override fun startStreaming(onFrame: (ByteArray) -> Unit) { log += "stream"; mic = onFrame }
    override fun stopStreaming() { log += "stopStream"; mic = null }
    override fun play(pcm24k: ByteArray) { log += "play:${pcm24k.size}" }
    override fun clear() { log += "clear" }
}

@OptIn(ExperimentalCoroutinesApi::class)
class EngineSelectionTest {
    private fun TestScope.conversation(config: VoiceConfig, picked: VoiceEngine?): Triple<VoiceConversation, FakeRemote, Pair<FakeDevice, FakeAudio>> {
        val remote = FakeRemote(config, picked)
        val device = FakeDevice()
        val audio = FakeAudio()
        return Triple(VoiceConversation(remote, device, audio, this), remote, device to audio)
    }

    @Test
    fun voiceChangedReachesTheNextConversationButNotTheOneGoingOn() = runTest(UnconfinedTestDispatcher()) {
        val (c, remote, _) = conversation(VoiceConfig(engine = VoiceEngine.API, providerName = "OpenAI Realtime"), VoiceEngine.API)
        c.begin(null, keylessOnly = false)
        assertEquals("OpenAI Realtime via the Mac", c.ui.value.engineLabel)
        c.configChanged(VoiceConfig(engine = VoiceEngine.API, providerName = "Google Gemini Live"))
        assertEquals("OpenAI Realtime", c.config.providerName)
        c.end()
        c.configChanged(VoiceConfig(engine = VoiceEngine.API, providerName = "Google Gemini Live"))
        assertEquals("Google Gemini Live", c.config.providerName)
        remote.config = VoiceConfig(engine = VoiceEngine.API, providerName = "Google Gemini Live")
        c.begin(null, keylessOnly = false)
        assertEquals("Google Gemini Live via the Mac", c.ui.value.engineLabel)
    }

    @Test
    fun apiEngineStreamsMicAudioAndPlaysTheMacsAudio() = runTest(UnconfinedTestDispatcher()) {
        val (c, remote, hw) = conversation(VoiceConfig(engine = VoiceEngine.API, providerName = "OpenAI"), VoiceEngine.API)
        val (device, audio) = hw
        c.begin(null, keylessOnly = false)
        assertEquals(VoiceEngine.API, c.engine)
        assertEquals(false, remote.forced)
        assertTrue("stream" in audio.log)
        assertFalse("listen" in device.log)
        audio.mic!!(ByteArray(1280))
        audio.mic!!(ByteArray(1280))
        assertEquals(listOf(0L, 1L), remote.frames.map { it.seq })
        assertEquals("pcm16k", remote.frames[0].format)
        assertEquals("conv1", remote.frames[0].header.let { it["conversation"].toString().trim('"') })
        c.onFrame(BinaryFrame(jsonOf("kind" to "voice", "conversation" to "conv1", "format" to "pcm24k", "seq" to 0), ByteArray(960)))
        assertTrue("play:960" in audio.log)
        c.onEvent("voice.clear", jsonOf("conversation" to "conv1"))
        assertTrue("clear" in audio.log)
        assertEquals("OpenAI via the Mac", c.ui.value.engineLabel)
    }

    @Test
    fun theMacsPickWinsWhenItSaysKeyless() = runTest(UnconfinedTestDispatcher()) {
        val (c, _, hw) = conversation(VoiceConfig(engine = VoiceEngine.API), VoiceEngine.KEYLESS)
        c.begin(null, keylessOnly = false)
        assertEquals(VoiceEngine.KEYLESS, c.engine)
        assertTrue("listen" in hw.first.log)
        assertFalse("stream" in hw.second.log)
    }

    @Test
    fun keylessOnlyForcesKeylessOnTheMacToo() = runTest(UnconfinedTestDispatcher()) {
        val (c, remote, _) = conversation(VoiceConfig(engine = VoiceEngine.API), VoiceEngine.API)
        c.begin(null, keylessOnly = true)
        assertEquals(true, remote.forced)
        assertEquals(VoiceEngine.KEYLESS, c.engine)
    }

    @Test
    fun fallbackSwitchesToKeylessAndKeepsTheConversation() = runTest(UnconfinedTestDispatcher()) {
        val (c, remote, hw) = conversation(VoiceConfig(engine = VoiceEngine.API, rate = 1.3f), VoiceEngine.API)
        val (device, audio) = hw
        c.begin("proj", keylessOnly = false)
        c.onEvent("voice.fallback", jsonOf("conversation" to "conv1", "reason" to "quota", "speech" to "The voice service failed, so I'll carry on with the phone's voice."))
        assertEquals(VoiceEngine.KEYLESS, c.engine)
        assertEquals("conv1", c.conversation)
        assertTrue("stopStream" in audio.log)
        assertEquals("The voice service failed, so I'll carry on with the phone's voice.", device.spoken.single().second)
        device.events!!.utteranceDone(device.spoken.single().first)
        assertEquals(KeylessState.LISTENING, c.machine.state)
        device.events!!.heard("carry on")
        assertTrue("say:conv1:carry on" in remote.calls)
        assertEquals(1.3f, device.rate)
    }

    @Test
    fun fallbackShowsTheMacsMessageElseASentenceForTheReason() = runTest(UnconfinedTestDispatcher()) {
        val (c, _, _) = conversation(VoiceConfig(engine = VoiceEngine.API), VoiceEngine.API)
        c.begin(null, keylessOnly = false)
        c.onEvent("voice.fallback", jsonOf("conversation" to "conv1", "reason" to "keyLocked", "speech" to "x",
            "message" to "The Mac couldn't read the Gemini key. Enter your login password on the Mac."))
        assertEquals("The Mac couldn't read the Gemini key. Enter your login password on the Mac.", c.ui.value.notice)

        val (d, _, _) = conversation(VoiceConfig(engine = VoiceEngine.API), VoiceEngine.API)
        d.begin(null, keylessOnly = false)
        d.onEvent("voice.fallback", jsonOf("conversation" to "conv1", "reason" to "quota", "speech" to "x"))
        assertEquals(VoiceConversation.fallbackNotice("quota", null), d.ui.value.notice)
        assertFalse(d.ui.value.notice!!.contains("Switched to on-phone voice"))
    }

    @Test
    fun keylessTurnEndToEndWithBargeIn() = runTest(UnconfinedTestDispatcher()) {
        val (c, remote, hw) = conversation(VoiceConfig(language = "da-DK"), VoiceEngine.KEYLESS)
        val device = hw.first
        c.begin(null, keylessOnly = false)
        assertTrue("configure:da-DK" in device.log)
        device.events!!.heard("hvad mangler")
        c.onEvent("voice.sentence", jsonOf("conversation" to "conv1", "turn" to "t1", "index" to 0, "text" to "To ting."))
        c.onEvent("voice.sentence", jsonOf("conversation" to "other", "turn" to "t1", "index" to 1, "text" to "Not mine."))
        assertEquals(listOf("To ting."), device.spoken.map { it.second })
        device.events!!.userStartedTalking()
        assertTrue("stopSpeak" in device.log)
        assertEquals(KeylessState.CHECKING, c.machine.state)
        assertEquals("Listening", c.ui.value.phase)
        advanceTimeBy(KeylessVoiceMachine.CONFIRM_MS + 1)
        assertFalse("no words: it wasn't the user", "interrupt:conv1" in remote.calls)
        assertEquals(listOf("To ting.", "To ting."), device.spoken.map { it.second })
        device.events!!.userStartedTalking()
        device.events!!.partial("vent")
        assertTrue("interrupt:conv1" in remote.calls)
        assertEquals(KeylessState.LISTENING, c.machine.state)
        c.end()
        assertTrue("end:conv1" in remote.calls)
    }

    @Test
    fun keylessConversationShowsEverythingSaidInOrder() = runTest(UnconfinedTestDispatcher()) {
        val (c, remote, hw) = conversation(VoiceConfig(), VoiceEngine.KEYLESS)
        val device = hw.first
        c.begin(null, keylessOnly = false)
        device.events!!.partial("what")
        assertEquals("what", c.ui.value.partial)
        device.events!!.heard("what needs me")
        assertEquals("", c.ui.value.partial)
        c.onEvent("voice.sentence", jsonOf("conversation" to "conv1", "turn" to "t1", "index" to 0, "text" to "Two things."))
        c.onEvent("voice.action", jsonOf("conversation" to "conv1", "name" to "backlog.list", "status" to "done", "speech" to "Listed."))
        device.events!!.utteranceDone(device.spoken.single().first)
        remote.queued = true
        device.events!!.heard("and the tests")
        c.onEvent("voice.done", jsonOf("conversation" to "conv1", "turn" to "t1", "text" to "Two things."))
        val said = c.ui.value.timeline.map {
            when (it) {
                is VoiceEntry.Said -> "${it.bubble.role}:${it.bubble.text}"
                is VoiceEntry.Done -> "card:${it.card.name}"
            }
        }
        assertEquals(
            listOf("user:what needs me", "assistant:t1:Two things.", "card:backlog.list", "user:and the tests", "status:${LivePhrases.next(LiveLanguage.EN)}"),
            said,
        )
        assertEquals(listOf("say:conv1:what needs me", "say:conv1:and the tests"), remote.calls.filter { it.startsWith("say:") })
    }

    @Test
    fun voiceApiTranscriptKeepsTheUsersWordsBeforeTheReplyToThem() = runTest(UnconfinedTestDispatcher()) {
        val (c, _, _) = conversation(VoiceConfig(engine = VoiceEngine.API), VoiceEngine.API)
        c.begin(null, keylessOnly = false)
        fun transcript(role: String, text: String, final: Boolean) =
            c.onEvent("voice.transcript", jsonOf("conversation" to "conv1", "role" to role, "text" to text, "final" to final))
        transcript("user", "find the bug", false)
        transcript("assistant", "Looking", false)
        assertEquals("Looking", c.ui.value.speaking)
        transcript("user", "find the bug", true)
        c.onEvent("voice.action", jsonOf("conversation" to "conv1", "name" to "session.new", "status" to "done", "speech" to "Started."))
        transcript("assistant", "Looking now. Found it.", true)
        assertEquals(null, c.ui.value.speaking)
        transcript("assistant", "Anything else", false)
        c.onEvent("voice.clear", jsonOf("conversation" to "conv1"))
        assertEquals("cut off, it stays as far as it got", null, c.ui.value.speaking)
        val said = c.ui.value.timeline.map {
            when (it) {
                is VoiceEntry.Said -> "${it.bubble.role}:${it.bubble.text}"
                is VoiceEntry.Done -> "card:${it.card.name}"
            }
        }
        assertEquals(
            listOf("user:find the bug", "assistant:Looking now. Found it.", "card:session.new", "assistant:Anything else"),
            said,
        )
    }

    @Test
    fun sessionVoiceShowsWhatItHearsAndHandsOverToOnPhoneVoiceWhenTheApiFails() = runTest(UnconfinedTestDispatcher()) {
        val (c, remote, hw) = conversation(VoiceConfig(engine = VoiceEngine.API, providerName = "Google Gemini Live"), VoiceEngine.API)
        var handedOver: String? = null
        var why: String? = null
        c.onSessionFallback = { id, reason -> handedOver = id; why = reason }
        c.begin("proj", keylessOnly = false, session = "s1")
        assertEquals("s1", remote.session)
        assertEquals("s1", c.ui.value.session)
        assertTrue("stream" in hw.second.log)
        c.onEvent("voice.transcript", jsonOf("conversation" to "conv1", "role" to "user", "text" to "find the", "final" to false))
        c.onEvent("voice.transcript", jsonOf("conversation" to "conv1", "role" to "user", "text" to "find the login bug", "final" to false))
        assertEquals("find the login bug", c.ui.value.partial)
        assertTrue(c.ui.value.bubbles.isEmpty())
        c.onEvent("voice.transcript", jsonOf("conversation" to "conv1", "role" to "user", "text" to "find the login bug", "final" to true))
        assertEquals("", c.ui.value.partial)
        c.onEvent("voice.fallback", jsonOf("conversation" to "conv1", "reason" to "other", "speech" to "x",
            "message" to "Google Gemini Live stopped working. It said: “Invalid argument”"))
        assertEquals("s1", handedOver)
        assertEquals("Google Gemini Live stopped working. It said: “Invalid argument”", why)
        assertFalse(c.ui.value.active)
        assertTrue("end:conv1" in remote.calls)
        assertTrue(hw.first.spoken.isEmpty())
    }

    @Test
    fun liveVoiceInANewChatFollowsTheSessionItStartsOrHandsOverBeforeThat() = runTest(UnconfinedTestDispatcher()) {
        val (c, remote, _) = conversation(VoiceConfig(engine = VoiceEngine.API, providerName = "Google Gemini Live"), VoiceEngine.API)
        val spec = NewSessionSpec("plan", assistant = true)
        c.begin("proj", keylessOnly = false, newSession = spec)
        assertEquals(spec, remote.newSession)
        assertEquals(spec, c.ui.value.newSession)
        assertEquals(null, c.ui.value.session)
        c.onEvent("voice.session", jsonOf("conversation" to "other", "session" to "s9"))
        assertEquals(null, c.ui.value.session)
        c.onEvent("voice.session", jsonOf("conversation" to "conv1", "session" to "s9"))
        assertEquals("s9", c.ui.value.session)
        assertTrue(c.ui.value.active)
        c.end()

        val (early, _, _) = conversation(VoiceConfig(engine = VoiceEngine.API), VoiceEngine.API)
        var handedOver: Pair<NewSessionSpec, String>? = null
        early.onNewSessionFallback = { s, why -> handedOver = s to why }
        early.begin("proj", keylessOnly = false, newSession = spec)
        early.onEvent("voice.fallback", jsonOf("conversation" to "conv1", "reason" to "network", "speech" to "x", "message" to "Lost it."))
        assertEquals(spec to "Lost it.", handedOver)
        assertFalse(early.ui.value.active)
    }

    @Test
    fun voiceActionCardsAreShown() = runTest(UnconfinedTestDispatcher()) {
        val (c, _, _) = conversation(VoiceConfig(), VoiceEngine.KEYLESS)
        c.begin(null, false)
        c.onEvent("voice.action", parseJsonObject("""{"conversation":"conv1","name":"factory.stop","status":"needs_confirmation","speech":"Stop it?","data":{"token":"k"}}""")!!)
        val card = c.ui.value.cards.single()
        assertEquals("k", card.token)
        assertEquals("Stop it?", card.speech)
    }
}

class VoiceConfigTest {
    @Test
    fun parsesKnownFieldsAndDropsEverythingElse() {
        val raw = parseJsonObject(
            """{"engine":"api","provider":"openai","providerName":"OpenAI","model":"gpt-realtime","rate":1.25,
               "voice":"alloy","confirmsRisky":false,"language":"en-US",
               "apiKey":"sk-live-123","api_key":"sk-2","secret":"s","token":"t"}""",
        )!!
        val c = VoiceConfig.parse(raw)
        assertEquals(VoiceEngine.API, c.engine)
        assertEquals(1.25f, c.rate)
        assertEquals(Locale.US, c.locale())
        assertFalse(c.confirmsRisky)
        val back = c.toJson()
        assertEquals(VoiceConfig.FIELDS, back.keys)
        assertFalse(back.toString().contains("sk-"))
        val properties = VoiceConfig::class.java.declaredFields.map { it.name.lowercase() }
        assertTrue(properties.none { "key" in it || "secret" in it || "token" in it })
    }

    @Test
    fun autoLanguageMeansTheDeviceLocaleAndRateIsClamped() {
        val c = VoiceConfig.parse(jsonOf("language" to "auto", "rate" to 7))
        assertEquals(Locale.GERMANY, c.locale(Locale.GERMANY))
        assertEquals(2f, c.rate)
        assertEquals(VoiceEngine.KEYLESS, VoiceConfig.parse(null).engine)
    }
}
