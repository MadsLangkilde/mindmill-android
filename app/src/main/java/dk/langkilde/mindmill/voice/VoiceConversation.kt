package dk.langkilde.mindmill.voice

import dk.langkilde.mindmill.remote.BinaryFrame
import dk.langkilde.mindmill.remote.EmptyJson
import dk.langkilde.mindmill.remote.bool
import dk.langkilde.mindmill.remote.int
import dk.langkilde.mindmill.remote.obj
import dk.langkilde.mindmill.remote.string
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
import kotlinx.serialization.json.JsonObject
import java.util.Locale

/** A session live voice starts with the first thing the user asks (`voice.start` with `newSession`). */
data class NewSessionSpec(val space: String, val assistant: Boolean, val ask: Boolean = false, val incognito: Boolean = false)

/** What `voice.say` answered: the [turn] the reply comes under, and [queued] when it waits for the answer under way (null from older Macs). */
data class SayResult(val turn: String?, val queued: Boolean? = null)

/** The Mac side of a conversation: `voice.*` methods. */
interface VoiceRemote {
    suspend fun config(): VoiceConfig
    /**
     * Returns the conversation id and the engine the Mac picked (null when it didn't say). With [session], live voice
     * in that work session through the voice API (fails when the Mac has none); with [newSession], the same for a
     * session the first request starts.
     */
    suspend fun start(scope: String?, forceKeyless: Boolean, session: String? = null, newSession: NewSessionSpec? = null): Pair<String, VoiceEngine?>
    suspend fun say(conversation: String, text: String): SayResult
    suspend fun interrupt(conversation: String)
    suspend fun end(conversation: String)
    fun sendFrame(frame: BinaryFrame): Boolean
}

/** Callbacks from the phone's microphone, recogniser and speech. */
interface DeviceEvents {
    fun partial(text: String)
    fun heard(text: String)
    /** An utterance ended without words. */
    fun heardNothing() {}
    /** The language the recogniser detected, as a BCP 47 tag (only when it detects one). */
    fun heardLanguage(tag: String) {}
    fun utteranceDone(utteranceId: String)
    fun userStartedTalking()
    fun deviceProblem(message: String)
    fun focusLost()
    fun focusGained()
}

/** The phone's speech hardware for the keyless engine. */
interface KeylessDevice {
    var events: DeviceEvents?
    fun configure(rate: Float, locale: Locale, voiceHint: String?)
    fun startListening()
    /** Recognises utterance after utterance until [stopListening]. */
    fun startDictating() = startListening()
    fun stopListening()
    fun speak(text: String, utteranceId: String)
    fun stopSpeaking()
    /** Watches for the user talking over the phone; [strict] once the phone took something else for them. */
    fun startBargeInWatch(strict: Boolean = false)
    fun stopBargeInWatch()
    fun begin()
    fun finish()
}

/** The API engine's audio: microphone frames out, the Mac's audio in. */
interface ApiAudio {
    fun startStreaming(onFrame: (ByteArray) -> Unit)
    fun stopStreaming()
    fun play(pcm24k: ByteArray)
    fun clear()
}

/**
 * Something said in a voice conversation: `user`, `assistant` (`assistant:<turn>` for a keyless reply), `status` (the
 * phone's own note) or `error`. [at] orders it among the action cards.
 */
data class Bubble(val role: String, val text: String, val final: Boolean = true, val at: Long = 0)

data class VoiceActionCard(
    val name: String,
    val status: String,
    val speech: String,
    val token: String?,
    val data: kotlinx.serialization.json.JsonElement? = null,
    val at: Long = 0,
)

/** The conversation in the order it happened: what was said, and the cards of what was done. */
sealed interface VoiceEntry {
    val at: Long

    data class Said(val bubble: Bubble) : VoiceEntry {
        override val at get() = bubble.at
    }

    data class Done(val card: VoiceActionCard) : VoiceEntry {
        override val at get() = card.at
    }
}

data class VoiceUi(
    val active: Boolean = false,
    val starting: Boolean = false,
    val engine: VoiceEngine = VoiceEngine.KEYLESS,
    val engineLabel: String = VoiceConfig.ON_PHONE,
    val phase: String = "Not talking",
    val partial: String = "",
    val bubbles: List<Bubble> = emptyList(),
    val cards: List<VoiceActionCard> = emptyList(),
    val notice: String? = null,
    val conversation: String? = null,
    val paused: Boolean = false,
    /** Live voice in this work session: the voice API talks, the session works. */
    val session: String? = null,
    /** Live voice for a new session: [session] is null until the first request starts it (`voice.session`). */
    val newSession: NewSessionSpec? = null,
) {
    val timeline: List<VoiceEntry>
        get() = (bubbles.map { VoiceEntry.Said(it) } + cards.map { VoiceEntry.Done(it) }).sortedBy { it.at }

    /** What the voice API is saying right now, as far as it has got. */
    val speaking: String? get() = bubbles.lastOrNull { it.role == "assistant" && !it.final }?.text
}

/**
 * One voice conversation with the Mac. Picks the engine (`api` streams audio through the Mac's relay, `keyless`
 * listens and speaks on the phone), routes `voice.*` events, and on `voice.fallback` carries on keyless in the
 * same conversation. Call everything on one thread.
 */
class VoiceConversation(
    private val remote: VoiceRemote,
    private val device: KeylessDevice,
    private val apiAudio: ApiAudio,
    private val scope: CoroutineScope,
) : DeviceEvents {
    private val _ui = MutableStateFlow(VoiceUi())
    val ui: StateFlow<VoiceUi> = _ui

    var conversation: String? = null
        private set
    var engine: VoiceEngine = VoiceEngine.KEYLESS
        private set
    var config: VoiceConfig = VoiceConfig()
        private set

    private var seq = 0L
    private var order = 0L
    private val replies = mutableMapOf<String, StringBuilder>()
    private var confirmTimer: Job? = null

    /** Live voice in a session lost its voice API: the app carries on with on-phone live chat in the session, and shows why. */
    var onSessionFallback: ((session: String, why: String) -> Unit)? = null
    /** The same for live voice whose new session hadn't started yet: on-phone live chat starts it instead. */
    var onNewSessionFallback: ((spec: NewSessionSpec, why: String) -> Unit)? = null

    val machine: KeylessVoiceMachine = KeylessVoiceMachine(object : KeylessEffects {
        override fun startListening() = device.startListening()
        override fun stopListening() = device.stopListening()
        override fun speak(text: String, utteranceId: String) = device.speak(text, utteranceId)
        override fun stopSpeaking() = device.stopSpeaking()
        override fun startBargeInWatch(strict: Boolean) = device.startBargeInWatch(strict)
        override fun stopBargeInWatch() = device.stopBargeInWatch()
        override fun say(text: String, request: Int) {
            add(Bubble("user", text))
            sendSay(text, request)
        }
        override fun interrupt() = sendInterrupt()
        override fun startConfirmTimer(ms: Long) {
            confirmTimer?.cancel()
            confirmTimer = scope.launch {
                delay(ms)
                confirmTimer = null
                machine.confirmOver()
            }
        }
        override fun cancelConfirmTimer() {
            confirmTimer?.cancel()
            confirmTimer = null
        }
        override fun note(text: String) = add(Bubble("status", text))
    }) { s -> if (engine == VoiceEngine.KEYLESS) _ui.update { it.copy(phase = phaseTitle(s), paused = s == KeylessState.PAUSED) } }

    init {
        device.events = this
    }

    suspend fun begin(scopeId: String?, keylessOnly: Boolean, session: String? = null, newSession: NewSessionSpec? = null) {
        if (_ui.value.active || _ui.value.starting) return
        _ui.value = VoiceUi(starting = true, phase = "Starting…", session = session, newSession = newSession)
        try {
            config = remote.config()
            val (conv, picked) = remote.start(scopeId, forceKeyless = keylessOnly, session = session, newSession = newSession)
            conversation = conv
            engine = if (keylessOnly) VoiceEngine.KEYLESS else picked ?: config.engine
            machine.language = LiveLanguage.of(config.language)
            device.configure(config.rate, config.locale(), config.voice)
            device.begin()
            _ui.value = VoiceUi(active = true, engine = engine, engineLabel = engineLabel(), conversation = conv, session = session, newSession = newSession)
            when (engine) {
                VoiceEngine.API -> startApi(conv)
                VoiceEngine.KEYLESS -> machine.start()
            }
        } catch (e: Exception) {
            conversation = null
            _ui.value = VoiceUi(notice = e.userMessage())
        }
    }

    fun end() {
        val conv = conversation ?: run { _ui.update { it.copy(starting = false) }; return }
        conversation = null
        machine.end()
        confirmTimer?.cancel()
        apiAudio.stopStreaming()
        apiAudio.clear()
        device.finish()
        _ui.update { it.copy(active = false, starting = false, phase = "Not talking", partial = "") }
        scope.launch { runCatching { remote.end(conv) } }
    }

    /** The stop button: barge in without saying anything. */
    fun stopSpeaking() {
        when (engine) {
            VoiceEngine.KEYLESS -> machine.stopSpeaking()
            VoiceEngine.API -> { apiAudio.clear(); sendInterrupt() }
        }
    }

    fun resume() = machine.resume()

    fun onEvent(name: String, data: JsonObject) {
        if (!name.startsWith("voice.")) return
        val conv = conversation ?: return
        if (data.string("conversation").let { it != null && it != conv }) return
        when (name) {
            "voice.session" -> data.text("session")?.let { id -> if (_ui.value.newSession != null) _ui.update { it.copy(session = id) } }
            "voice.sentence" -> {
                val turn = data.text("turn") ?: return
                val text = data.string("text") ?: return
                replies.getOrPut(turn) { StringBuilder() }.apply { if (isNotEmpty()) append(' '); append(text) }
                showReply(turn, replies[turn].toString(), final = false)
                if (engine == VoiceEngine.KEYLESS) machine.sentence(turn, data.int("index") ?: 0, text)
            }
            "voice.done" -> {
                val turn = data.text("turn") ?: return
                val text = data.string("text") ?: replies[turn]?.toString().orEmpty()
                replies.remove(turn)
                if (text.isNotBlank()) showReply(turn, text, final = true)
                if (engine == VoiceEngine.KEYLESS) machine.done(turn, text)
            }
            "voice.action" -> {
                val d = data.obj("data") ?: EmptyJson
                val card = VoiceActionCard(
                    name = data.string("name") ?: "action",
                    status = data.string("status") ?: "done",
                    speech = data.string("speech").orEmpty(),
                    token = data.string("token") ?: d.string("token"),
                    data = data["data"]?.takeIf { it !is kotlinx.serialization.json.JsonNull },
                    at = ++order,
                )
                _ui.update { it.copy(cards = it.cards + card) }
            }
            "voice.error" -> {
                val message = data.string("message") ?: "Something went wrong."
                if (engine == VoiceEngine.KEYLESS) {
                    add(Bubble("error", message))
                    machine.announce(message)
                } else _ui.update { it.copy(notice = message) }
            }
            "voice.transcript" -> {
                val role = data.string("role") ?: "assistant"
                val text = data.string("text") ?: return
                val final = data.bool("final") ?: true
                if (role == "user" && !final) _ui.update { it.copy(partial = text) }
                else _ui.update { it.copy(bubbles = transcribed(it.bubbles, role, text, final), partial = if (role == "user") "" else it.partial) }
            }
            "voice.state" -> if (engine == VoiceEngine.API) {
                _ui.update { it.copy(phase = (data.string("state") ?: "").replaceFirstChar { c -> c.uppercase() }) }
            }
            "voice.clear" -> if (engine == VoiceEngine.API) {
                apiAudio.clear()
                _ui.update { u -> u.copy(bubbles = u.bubbles.map { if (it.role == "assistant" && !it.final) it.copy(final = true) else it }) }
            }
            "voice.fallback" -> fallBack(data.string("speech").orEmpty(), fallbackNotice(data.string("reason"), data.string("message")))
        }
    }

    fun onFrame(frame: BinaryFrame) {
        if (engine != VoiceEngine.API || frame.kind != "voice" || frame.format != "pcm24k") return
        val conv = conversation ?: return
        if (frame.header.string("conversation").let { it != null && it != conv }) return
        apiAudio.play(frame.payload)
    }

    override fun partial(text: String) {
        _ui.update { it.copy(partial = text) }
        if (engine == VoiceEngine.KEYLESS) machine.partial(text)
    }

    override fun heard(text: String) {
        _ui.update { it.copy(partial = "") }
        machine.heard(text)
    }

    override fun heardNothing() = machine.heardNothing()

    override fun utteranceDone(utteranceId: String) = machine.utteranceDone(utteranceId)

    override fun userStartedTalking() = machine.soundWhileSpeaking()

    override fun deviceProblem(message: String) = _ui.update { it.copy(notice = message) }

    override fun focusLost() {
        when (engine) {
            VoiceEngine.KEYLESS -> machine.pause()
            VoiceEngine.API -> { apiAudio.clear(); apiAudio.stopStreaming(); _ui.update { it.copy(paused = true, phase = "Paused") } }
        }
    }

    override fun focusGained() {
        val conv = conversation ?: return
        when (engine) {
            VoiceEngine.KEYLESS -> machine.resume()
            VoiceEngine.API -> if (_ui.value.paused) { _ui.update { it.copy(paused = false) }; startApi(conv) }
        }
    }

    fun dismissNotice() = _ui.update { it.copy(notice = null) }

    /** The Mac's voice settings changed (`voice.changed`): the next conversation uses them; one going on keeps its engine. */
    fun configChanged(c: VoiceConfig) {
        if (conversation == null) config = c
    }

    fun dropCard(card: VoiceActionCard) = _ui.update { it.copy(cards = it.cards - card) }

    private fun fallBack(speech: String, notice: String) {
        if (conversation == null) return
        _ui.value.session?.let { id ->
            end()
            onSessionFallback?.invoke(id, notice)
            return
        }
        _ui.value.newSession?.let { spec ->
            end()
            onNewSessionFallback?.invoke(spec, notice)
            return
        }
        if (engine == VoiceEngine.API) {
            apiAudio.stopStreaming()
            apiAudio.clear()
        }
        engine = VoiceEngine.KEYLESS
        machine.language = LiveLanguage.of(config.language)
        _ui.update { it.copy(engine = engine, engineLabel = engineLabel(), notice = notice) }
        if (machine.state == KeylessState.IDLE || machine.state == KeylessState.PAUSED) machine.start()
        if (speech.isNotBlank()) machine.announce(speech)
    }

    private fun startApi(conv: String) {
        _ui.update { it.copy(phase = "Listening") }
        apiAudio.startStreaming { pcm ->
            remote.sendFrame(BinaryFrame.voice(conv, seq++, pcm))
        }
    }

    private fun sendSay(text: String, request: Int) {
        val conv = conversation ?: return
        scope.launch {
            try {
                val r = remote.say(conv, text)
                if (conversation == conv) machine.turnStarted(request, r.turn, r.queued)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (conversation == conv) machine.sayFailed(request, e.userMessage())
            }
        }
    }

    private fun sendInterrupt() {
        val conv = conversation ?: return
        scope.launch { runCatching { remote.interrupt(conv) } }
    }

    private fun showReply(turn: String, text: String, final: Boolean) {
        _ui.update { u ->
            val i = u.bubbles.indexOfLast { it.role == "assistant:$turn" }
            u.copy(bubbles = if (i >= 0) u.bubbles.toMutableList().also { it[i] = it[i].copy(text = text, final = final) }
                else u.bubbles + Bubble("assistant:$turn", text, final, ++order))
        }
    }

    private fun add(b: Bubble) = _ui.update { it.copy(bubbles = it.bubbles + b.copy(at = ++order)) }

    /**
     * A `voice.transcript` into the bubbles: a reply in progress grows in its own bubble until it is final (or cut
     * off by `voice.clear`); the user's final words that arrive once the reply to them has begun go before it.
     */
    private fun transcribed(bubbles: List<Bubble>, role: String, text: String, final: Boolean): List<Bubble> {
        val list = bubbles.toMutableList()
        val open = list.indexOfLast { it.role == role && !it.final }
        if (open >= 0) {
            list[open] = list[open].copy(text = text, final = final)
            return list
        }
        val answering = if (role == "user") list.indexOfFirst { it.role == "assistant" && !it.final } else -1
        if (answering < 0) return list + Bubble(role, text, final, ++order)
        val reply = list[answering]
        list[answering] = Bubble(role, text, final, reply.at)
        list.add(answering + 1, reply.copy(at = ++order))
        return list
    }

    private fun engineLabel() = when (engine) {
        VoiceEngine.KEYLESS -> VoiceConfig.ON_PHONE
        VoiceEngine.API -> config.apiLabel
    }

    private fun phaseTitle(s: KeylessState) = when (s) {
        KeylessState.IDLE -> "Not talking"
        KeylessState.LISTENING -> "Listening"
        KeylessState.SENDING -> "Thinking"
        KeylessState.SPEAKING -> "Speaking"
        KeylessState.CHECKING -> "Listening"
        KeylessState.PAUSED -> "Paused"
    }

    companion object {
        /** What `voice.fallback` shows: the Mac's own [message] (why, and what to do), else a sentence for its [reason]. */
        fun fallbackNotice(reason: String?, message: String?): String = message?.trim()?.takeIf { it.isNotEmpty() } ?: when (reason) {
            "badKey" -> "The voice API refused the Mac's key, so the phone's own voice took over. Check the key in the voice settings."
            "quota" -> "The voice API's quota or credit ran out, so the phone's own voice took over."
            "network" -> "The Mac lost its connection to the voice API, so the phone's own voice took over."
            "keyLocked" -> "The Mac couldn't read its voice API key: macOS is asking for your login password there. Enter it on the Mac, " +
                "or send the key again from the voice settings. The phone's own voice took over meanwhile."
            else -> "The voice API stopped working, so the phone's own voice took over."
        }
    }
}
