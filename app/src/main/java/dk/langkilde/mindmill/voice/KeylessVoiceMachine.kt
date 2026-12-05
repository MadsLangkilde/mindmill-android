package dk.langkilde.mindmill.voice

import java.util.TreeMap

/** What the keyless conversation asks of the phone and the Mac. */
interface KeylessEffects {
    fun startListening()
    fun stopListening()
    fun speak(text: String, utteranceId: String)
    /** Stops speech at once and drops everything queued. */
    fun stopSpeaking()
    /** Watches for the user talking over the phone; [strict] once the phone took something else for them. */
    fun startBargeInWatch(strict: Boolean)
    fun stopBargeInWatch()
    /** Sends what the user said with `voice.say`; its answer comes back to [KeylessVoiceMachine.turnStarted] with [request]. */
    fun say(text: String, request: Int)
    fun interrupt()
    /** Calls [KeylessVoiceMachine.confirmOver] after [ms]. */
    fun startConfirmTimer(ms: Long)
    fun cancelConfirmTimer()
    /** Something the phone says of its own (that a request waits its turn), for the conversation to show. */
    fun note(text: String)
}

/** CHECKING: speech stopped for a sound, and it listens whether that was the user talking. */
enum class KeylessState { IDLE, LISTENING, SENDING, SPEAKING, CHECKING, PAUSED }

/**
 * The keyless engine's turn-taking. What the user says goes with `voice.say`, also while an answer is on its way:
 * the recogniser listens whenever the phone isn't speaking, and the Mac keeps what comes meanwhile for after the
 * answer under way. Each turn's `voice.sentence`s are spoken in order, and a turn only after the one before it, so
 * nothing new cuts off what is being said, nor the user, whose words in progress hold it back. A sound over the
 * phone's speech stops it and listens: words within [CONFIRM_MS] make it a barge-in (`voice.interrupt`, the rest of
 * that answer dropped); none, and the cut sentence is said again from its start. The stop button stops everything
 * at once. Everything runs on one thread.
 */
class KeylessVoiceMachine(
    private val fx: KeylessEffects,
    private val onState: (KeylessState) -> Unit = {},
) {
    var state = KeylessState.IDLE
        private set(value) {
            if (field != value) { field = value; onState(value) }
        }

    var language = LiveLanguage.EN

    private data class Line(val id: String, val text: String, val turn: String?)

    /** Turns to speak, in order; the first is the one being answered. */
    private val order = mutableListOf<String>()
    /** The whole reply of each turn whose `voice.done` came. */
    private val finished = mutableMapOf<String, String>()
    private val spokeIn = mutableSetOf<String>()
    private val buffered = mutableMapOf<String, TreeMap<Int, String>>()
    private val nextIndex = mutableMapOf<String, Int>()
    /** Turns that are over: spoken, stopped or superseded. Anything late for them is ignored. */
    private val over = mutableSetOf<String>()
    /** `voice.say` requests without an answer yet, and those of them the user stopped. */
    private val asking = mutableSetOf<Int>()
    private val stale = mutableSetOf<Int>()
    /** Handed to speech and not finished; the first is being said. */
    private val lines = ArrayDeque<Line>()
    private var requests = 0
    private var n = 0
    private var listening = false
    private var hearing = false
    private var watching = false
    private var falseAlarms = 0

    /** The turn being answered now, if any. */
    val currentTurn: String? get() = order.firstOrNull()
    val queuedUtterances: Int get() = lines.size

    fun start() {
        reset()
        state = KeylessState.LISTENING
        listen()
    }

    /** The recogniser has words for what is being said: nothing is spoken over them until they are done. */
    fun partial(text: String) {
        if (text.isBlank()) return
        if (state == KeylessState.CHECKING) confirmBargeIn()
        if (state == KeylessState.LISTENING || state == KeylessState.SENDING) hearing = true
    }

    /** One utterance recognised; true when it goes to the Mac. */
    fun heard(text: String): Boolean {
        listening = false
        hearing = false
        when (state) {
            KeylessState.CHECKING -> {
                if (text.isBlank()) { falseAlarm(); return false }
                confirmBargeIn()
            }
            KeylessState.LISTENING, KeylessState.SENDING -> Unit
            else -> return false
        }
        if (text.isBlank()) {
            drain()
            settle()
            return false
        }
        val request = requests++
        asking += request
        if (state == KeylessState.LISTENING) state = KeylessState.SENDING
        fx.say(text.trim(), request)
        drain()
        settle()
        return true
    }

    /** The recogniser heard no words. */
    fun heardNothing() {
        if (state == KeylessState.CHECKING) { falseAlarm(); return }
        if (!hearing) return
        hearing = false
        drain()
        settle()
    }

    /**
     * The `voice.say` answer for [request]: the [turn] its answer comes under, and [queued] when it waits for the
     * answer under way (null from an older Mac, which stopped that answer instead).
     */
    fun turnStarted(request: Int, turn: String?, queued: Boolean?) {
        asking -= request
        if (stale.remove(request)) {
            turn?.let(::drop)
            settle()
            return
        }
        if (turn == null || turn in over || state == KeylessState.IDLE) {
            settle()
            return
        }
        if (queued == null) order.filter { it != turn && it !in finished }.forEach(::drop)
        val behind = order.any { it != turn }
        if (turn !in order) order += turn
        if (queued == true && behind) {
            val text = LivePhrases.next(language)
            fx.note(text)
            if (state == KeylessState.SENDING && !hearing) speakLine(Line(id(), text, null))
        }
        drain()
        settle()
    }

    /** `voice.say` failed: say why. */
    fun sayFailed(request: Int, message: String) {
        asking -= request
        stale -= request
        announce(message)
    }

    fun sentence(turn: String, index: Int, text: String) {
        if (turn in over || state == KeylessState.IDLE) return
        buffered.getOrPut(turn) { TreeMap() }[index] = text
        if (turn !in order) {
            if (stale.isNotEmpty()) return
            order += turn
        }
        drain()
        settle()
    }

    fun done(turn: String, text: String) {
        if (turn in over || state == KeylessState.IDLE) return
        finished[turn] = text
        if (turn !in order) {
            if (stale.isNotEmpty()) return
            order += turn
        }
        drain()
        settle()
    }

    /** Says something that isn't part of an answer (an error, why the voice changed); it ends the answer under way. */
    fun announce(text: String) {
        if (state == KeylessState.IDLE || state == KeylessState.PAUSED || text.isBlank()) return
        order.firstOrNull()?.takeIf { it !in finished }?.let { finished[it] = "" }
        asking.clear()
        speakLine(Line(id(), text, null))
        drain()
        settle()
    }

    fun utteranceDone(utteranceId: String) {
        val at = lines.indexOfFirst { it.id == utteranceId }
        if (at < 0) return
        repeat(at + 1) { lines.removeFirst() }
        settle()
    }

    /** The stop button: stop speaking, stop the answer and what was asked meanwhile, and listen. */
    fun stopSpeaking() {
        if (state != KeylessState.SPEAKING && state != KeylessState.SENDING && state != KeylessState.CHECKING) return
        fx.stopSpeaking()
        fx.cancelConfirmTimer()
        lines.clear()
        stopWatch()
        order.toList().forEach(::drop)
        stale += asking
        falseAlarms = 0
        fx.interrupt()
        state = KeylessState.LISTENING
        listen()
    }

    /** The detector heard something while the phone spoke: stop, and listen whether it is the user. */
    fun soundWhileSpeaking() {
        if (state != KeylessState.SPEAKING) return
        fx.stopSpeaking()
        stopWatch()
        state = KeylessState.CHECKING
        listen()
        fx.startConfirmTimer(CONFIRM_MS)
    }

    /** No words came while checking: it was the phone's own voice or a noise. */
    fun confirmOver() {
        if (state == KeylessState.CHECKING) falseAlarm()
    }

    /** Another app took the audio: stop where it is, keeping what is left to say. */
    fun pause() {
        if (state == KeylessState.IDLE || state == KeylessState.PAUSED) return
        fx.stopSpeaking()
        silence()
        hearing = false
        stopWatch()
        fx.cancelConfirmTimer()
        state = KeylessState.PAUSED
    }

    /** The audio is back: say again from the start of the sentence that was cut, then the rest. */
    fun resume() {
        if (state != KeylessState.PAUSED) return
        falseAlarms = 0
        state = KeylessState.SPEAKING
        sayAgain()
        drain()
        settle()
    }

    fun end() {
        if (state == KeylessState.IDLE) return
        fx.stopSpeaking()
        fx.stopListening()
        fx.stopBargeInWatch()
        fx.cancelConfirmTimer()
        reset()
        state = KeylessState.IDLE
    }

    private fun confirmBargeIn() {
        fx.cancelConfirmTimer()
        lines.firstOrNull()?.turn?.let(::drop)
        lines.clear()
        order.firstOrNull { it !in finished }?.let(::drop)
        falseAlarms = 0
        fx.interrupt()
        state = if (order.isEmpty() && asking.isEmpty()) KeylessState.LISTENING else KeylessState.SENDING
    }

    private fun falseAlarm() {
        fx.cancelConfirmTimer()
        falseAlarms++
        silence()
        state = KeylessState.SPEAKING
        sayAgain()
        drain()
        settle()
    }

    private fun sayAgain() {
        val again = lines.toList()
        lines.clear()
        again.forEach { speakLine(it.copy(id = id())) }
    }

    /** Speaks what can be spoken: the current turn's sentences in order, and the next turn once it is finished. */
    private fun drain() {
        if (hearing || state == KeylessState.PAUSED || state == KeylessState.CHECKING || state == KeylessState.IDLE) return
        while (order.isNotEmpty()) {
            val turn = order.first()
            val buf = buffered[turn]
            var next = nextIndex[turn] ?: 0
            while (buf != null) {
                val text = buf.remove(next) ?: break
                speakLine(Line(id(), text, turn))
                next++
            }
            nextIndex[turn] = next
            val whole = finished[turn] ?: break
            buffered.remove(turn)?.values?.forEach { speakLine(Line(id(), it, turn)) }
            if (turn !in spokeIn && whole.isNotBlank()) speakLine(Line(id(), whole, turn))
            drop(turn)
        }
    }

    /** Nothing left to say: listen, thinking while an answer is still to come. */
    private fun settle() {
        if (lines.isNotEmpty()) return
        if (state != KeylessState.SPEAKING && state != KeylessState.SENDING && state != KeylessState.LISTENING) return
        if (state == KeylessState.SPEAKING) {
            stopWatch()
            falseAlarms = 0
        }
        state = if (order.isEmpty() && asking.isEmpty()) KeylessState.LISTENING else KeylessState.SENDING
        listen()
    }

    private fun speakLine(line: Line) {
        if (state == KeylessState.CHECKING || state == KeylessState.PAUSED) {
            lines += line
            return
        }
        if (state != KeylessState.SPEAKING) {
            silence()
            hearing = false
            state = KeylessState.SPEAKING
        }
        if (!watching && falseAlarms < MAX_FALSE_ALARMS) {
            watching = true
            fx.startBargeInWatch(strict = falseAlarms > 0)
        }
        lines += line
        line.turn?.let { spokeIn += it }
        fx.speak(line.text, line.id)
    }

    private fun drop(turn: String) {
        order.remove(turn)
        buffered.remove(turn)
        nextIndex.remove(turn)
        finished.remove(turn)
        spokeIn.remove(turn)
        over += turn
    }

    private fun id() = "u${n++}"

    private fun stopWatch() {
        if (watching) { watching = false; fx.stopBargeInWatch() }
    }

    private fun listen() {
        if (listening) return
        listening = true
        fx.startListening()
    }

    private fun silence() {
        if (!listening) return
        listening = false
        fx.stopListening()
    }

    private fun reset() {
        order.clear()
        finished.clear()
        spokeIn.clear()
        buffered.clear()
        nextIndex.clear()
        over.clear()
        asking.clear()
        stale.clear()
        lines.clear()
        listening = false
        hearing = false
        watching = false
        falseAlarms = 0
    }

    companion object {
        /** How long after stopping for a sound words have to come for it to be the user talking. */
        const val CONFIRM_MS = LiveChatMachine.CONFIRM_MS
        /** False alarms in one stretch of speech after which it stops watching (the stop button still works). */
        const val MAX_FALSE_ALARMS = LiveChatMachine.MAX_FALSE_ALARMS
    }
}
