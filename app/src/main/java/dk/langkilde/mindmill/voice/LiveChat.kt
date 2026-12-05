package dk.langkilde.mindmill.voice

import dk.langkilde.mindmill.remote.Sender
import dk.langkilde.mindmill.remote.SessionChat
import dk.langkilde.mindmill.remote.SessionChats
import dk.langkilde.mindmill.remote.jsonOf
import dk.langkilde.mindmill.remote.text
import dk.langkilde.mindmill.remote.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import java.util.Locale

data class LiveUi(
    val active: Boolean = false,
    val phase: LivePhase = LivePhase.IDLE,
    /** The session it talks in; null until a new one is made from the first thing said. */
    val session: String? = null,
    /** Started from the new-session screen, which opens the session once it exists. */
    val fromNew: Boolean = false,
    val partial: String = "",
    /** Heard and not sent yet: sent after a pause, or with the send button. */
    val draft: String = "",
    /** The session works, so it can be stopped, and what is said now waits for it. */
    val working: Boolean = false,
    val notice: String? = null,
)

/**
 * Live chat in a session, on the phone: recognise speech until the user pauses, send it with `session.send` (or
 * `session.new` for a new session), say a short acknowledgement at once, keep listening while the session works
 * (more is sent and waits there for the turn under way, "stop" stops it), and speak every reply that comes, in order.
 * It works on the same transcript as the session's chat ([chats]), so what is said shows there at once, stays there
 * to send again if it fails, and what the phone says besides the replies shows as notes. The turn-taking is
 * [LiveChatMachine]; this wires it to the phone's speech and the Mac.
 */
class LiveChat(
    private val call: suspend (String, JsonObject) -> JsonObject,
    private val device: KeylessDevice,
    private val scope: CoroutineScope,
) : DeviceEvents {
    private val _ui = MutableStateFlow(LiveUi())
    val ui: StateFlow<LiveUi> = _ui

    /** The session transcripts open on the phone, shared by the chat screens and live chat. */
    val chats = SessionChats(call)

    private var chat: SessionChat? = null
    private val onChat: () -> Unit = { onChatChanged() }
    private val follower = ReplyFollower()
    private val sendLock = Mutex()
    private var newSpace = "plan"
    private var newScope: String? = null
    private var newAssistant = false
    private var newAsk = false
    private var newIncognito = false
    private var config = VoiceConfig()
    private var sendTimer: Job? = null
    private var confirmTimer: Job? = null
    private var generation = 0
    private var inFlight = 0
    private var awaitingAnswer = false
    /** Notes said before the session existed, for its chat once it does. */
    private val unplaced = mutableListOf<String>()

    private val machine: LiveChatMachine = LiveChatMachine(object : LiveEffects {
        override fun startListening() = device.startDictating()
        override fun stopListening() = device.stopListening()
        override fun speak(text: String, utteranceId: String) = device.speak(text, utteranceId)
        override fun stopSpeaking() = device.stopSpeaking()
        override fun startBargeInWatch(strict: Boolean) = device.startBargeInWatch(strict)
        override fun stopBargeInWatch() = device.stopBargeInWatch()
        override fun send(text: String) = sendNow(text)
        override fun stopSession() = stopSessionNow()
        override fun startSendTimer(ms: Long) {
            sendTimer?.cancel()
            sendTimer = scope.launch {
                delay(ms)
                sendTimer = null
                machine.pauseOver()
                sync()
            }
        }
        override fun cancelSendTimer() {
            sendTimer?.cancel()
            sendTimer = null
        }
        override fun startConfirmTimer(ms: Long) {
            confirmTimer?.cancel()
            confirmTimer = scope.launch {
                delay(ms)
                confirmTimer = null
                machine.confirmOver()
                sync()
            }
        }
        override fun cancelConfirmTimer() {
            confirmTimer?.cancel()
            confirmTimer = null
        }
        override fun note(text: String) {
            chat?.note(text) ?: run { unplaced += text }
        }
    }) { p ->
        val keepsPartial = p == LivePhase.LISTENING || p == LivePhase.WAITING
        _ui.update { it.copy(phase = p, partial = if (keepsPartial) it.partial else "") }
    }

    init {
        device.events = this
    }

    val active: Boolean get() = _ui.value.active

    /** Talks live in the session [id]. */
    fun startInSession(id: String) = begin(LiveUi(active = true, session = id))

    /**
     * Listens for the first thing to say, which starts a new session in [space] and [scopeId] (Plan's [assistant],
     * from Ask Mindmill with [ask], kept nowhere with [incognito]).
     */
    fun startNew(space: String, scopeId: String?, assistant: Boolean, ask: Boolean = false, incognito: Boolean = false) {
        newSpace = space
        newScope = scopeId
        newAssistant = assistant
        newAsk = ask
        newIncognito = incognito
        begin(LiveUi(active = true, fromNew = true))
    }

    private fun begin(start: LiveUi) {
        if (active) end()
        val run = ++generation
        follower.reset()
        unplaced.clear()
        inFlight = 0
        awaitingAnswer = false
        _ui.value = start.copy(phase = LivePhase.LISTENING)
        scope.launch {
            config = runCatching { VoiceConfig.parse(call("voice.config", jsonOf())) }.getOrDefault(VoiceConfig())
            if (run != generation) return@launch
            machine.language = LiveLanguage.of(config.language)
            device.configure(config.rate, config.locale(), config.voice)
            (device as? AndroidKeylessDevice)?.detectLanguages = if (config.followsPhone) DETECTED else emptyList()
            device.begin()
            start.session?.let { attach(it, fromStart = false) }
            if (run != generation) return@launch
            machine.start()
            onChatChanged()
            sync()
        }
    }

    fun end() {
        if (!_ui.value.active) return
        generation++
        machine.end()
        device.finish()
        follower.reset()
        sendTimer?.cancel()
        confirmTimer?.cancel()
        detach()
        unplaced.clear()
        _ui.update { it.copy(active = false, phase = LivePhase.IDLE, partial = "", draft = "", working = false) }
    }

    /** The new-session screen opened the session it made. */
    fun handedOver() = _ui.update { it.copy(fromNew = false) }

    /** The stop button while it speaks: stop talking and listen. */
    fun stopSpeaking() { machine.stopSpeaking(); sync() }

    /** Stop the session's work. */
    fun stopWork() { machine.stopWork(); sync() }

    /** Carry on after another app had the audio. */
    fun resume() { machine.resume(); sync() }

    /** Send what was heard now instead of waiting for the pause. */
    fun sendHeard() {
        val partial = _ui.value.partial
        _ui.update { it.copy(partial = "") }
        machine.sendNow(partial)
        sync()
    }

    /** Throw away what was heard and not sent. */
    fun clearHeard() {
        if (_ui.value.draft.isEmpty()) return
        machine.discardDraft()
        sync()
    }

    private fun sync() = _ui.update { it.copy(draft = machine.draft, working = machine.working) }

    private suspend fun attach(id: String, fromStart: Boolean) {
        val c = chats.acquire(id)
        chat = c
        c.addListener(onChat)
        c.fetch()
        if (chat !== c) return
        follower.start(if (fromStart) 0 else c.log.confirmedItems.size)
        unplaced.forEach(c::note)
        unplaced.clear()
        onChatChanged()
    }

    private fun detach() {
        val c = chat ?: return
        chat = null
        c.removeListener(onChat)
        chats.release(c.id)
    }

    private fun stopSessionNow() {
        val id = _ui.value.session ?: return
        scope.launch {
            try {
                call("session.stop", jsonOf("id" to id))
            } catch (_: Exception) {
                // An older Mac has session.stop only as an action, which asks first; saying "stop" was the answer.
                runCatching {
                    val r = call("action.run", jsonOf("name" to "session.stop", "params" to mapOf("id" to id), "voice" to true))
                    r.text("token")?.let { call("action.confirm", jsonOf("token" to it)) }
                }.onFailure { e -> _ui.update { it.copy(notice = "Couldn't stop the session: ${(e as? Exception)?.userMessage() ?: e.message}") } }
            }
            chat?.takeIf { it.id == id }?.fetch()
        }
    }

    fun dismissNotice() = _ui.update { it.copy(notice = null) }

    /** `session.changed` from the Mac. */
    fun onSessionChanged(id: String?) {
        val c = chat ?: return
        if (active && id == c.id) scope.launch { c.fetch() }
    }

    /**
     * Sends what was said, one at a time so more said while a new session is being made goes to that session. In a
     * session it shows in the chat at once, before it goes.
     */
    private fun sendNow(text: String) {
        inFlight++
        awaitingAnswer = true
        val shown = chat?.let { it to it.queue(text, spoken = true) }
        scope.launch {
            sendLock.withLock {
                try {
                    val target = shown ?: chat?.let { it to it.queue(text, spoken = true) }
                    if (target != null) target.first.deliver(target.second, text, spoken = true)
                    else startSession(text)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    awaitingAnswer = false
                    if (active) {
                        _ui.update { it.copy(notice = "Not sent: ${e.userMessage()}") }
                        if (chat == null) machine.giveBack(text)
                        machine.failed(LivePhrases.notSent(machine.language))
                    }
                } finally {
                    inFlight--
                    onChatChanged()
                    sync()
                }
            }
        }
    }

    private suspend fun startSession(text: String) {
        if (!active) return
        val r = call("session.new", jsonOf(
            "space" to newSpace, "scope" to newScope, "message" to text, "spoken" to true,
            "assistant" to (if (newAssistant) true else null),
            "ask" to (if (newAsk) true else null),
            "incognito" to (if (newIncognito) true else null),
        ))
        val made = r.text("id") ?: throw IllegalStateException("The Mac didn't start a session.")
        if (!active) return
        _ui.update { it.copy(session = made) }
        attach(made, fromStart = true)
    }

    /** The transcript changed: speak what is new, in order, and tell the machine whether the session works. */
    private fun onChatChanged() {
        if (!active) return
        val c = chat ?: run {
            machine.sessionWorking(inFlight > 0)
            return
        }
        if (!follower.following) return
        val replies = follower.follow(c.log.confirmedItems)
        val language = machine.language
        replies.forEach { r ->
            val item = r.item
            val said = if (item.role == "error") {
                item.body.lineSequence().firstOrNull()?.trim().orEmpty().ifBlank { LivePhrases.problem(language) }
            } else SpokenText.of(item.body, language)
            val about = if (r.about.isEmpty()) "" else LivePhrases.about(r.about.map(Sender::name), language) + " "
            machine.reply(about + said)
        }
        if (replies.isNotEmpty()) awaitingAnswer = false
        val busy = inFlight > 0 || c.log.busy || c.log.queued > 0
        if (!busy && awaitingAnswer) {
            awaitingAnswer = false
            machine.notice(LivePhrases.noAnswer(language))
        }
        machine.sessionWorking(busy)
        sync()
    }

    override fun partial(text: String) {
        _ui.update { it.copy(partial = text) }
        machine.partial(text)
    }

    override fun heard(text: String) {
        _ui.update { it.copy(partial = "") }
        machine.heard(text)
        sync()
    }

    override fun heardNothing() {
        _ui.update { it.copy(partial = "") }
        machine.heardNothing()
        sync()
    }

    /** The user speaks another of the two languages than before: answer and acknowledge in that one. */
    override fun heardLanguage(tag: String) {
        if (!config.followsPhone) return
        val language = LiveLanguage.of(tag)
        if (language == machine.language) return
        machine.language = language
        device.configure(config.rate, Locale.forLanguageTag(if (language == LiveLanguage.DA) "da-DK" else "en-US"), config.voice)
    }

    override fun utteranceDone(utteranceId: String) { machine.utteranceDone(utteranceId); sync() }

    override fun userStartedTalking() { machine.soundWhileSpeaking(); sync() }

    override fun deviceProblem(message: String) = _ui.update { it.copy(notice = message) }

    override fun focusLost() { machine.pause(); sync() }

    override fun focusGained() { machine.resume(); sync() }

    private companion object {
        /** What live chat tells apart when the language follows the phone. */
        val DETECTED = listOf("da-DK", "en-US")
    }
}
