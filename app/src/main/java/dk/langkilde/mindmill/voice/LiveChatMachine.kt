package dk.langkilde.mindmill.voice

import dk.langkilde.mindmill.remote.ChatItem
import dk.langkilde.mindmill.remote.ReplyPart
import dk.langkilde.mindmill.remote.ReplyParts
import dk.langkilde.mindmill.remote.Sender
import java.util.Locale
import kotlin.random.Random

/** The languages live chat speaks: Danish, else English. */
enum class LiveLanguage {
    EN, DA;

    companion object {
        /** From `voice.config`'s `language` (`auto`, `da-DK`, `en-US`); `auto` follows the phone. */
        fun of(configLanguage: String?, device: Locale = Locale.getDefault()): LiveLanguage {
            val tag = configLanguage?.takeIf { it.isNotBlank() && it != "auto" } ?: device.toLanguageTag()
            return if (tag.lowercase().startsWith("da")) DA else EN
        }
    }
}

/**
 * The short "I heard you" said the moment what the user said is on its way, before the real answer. Never the same
 * twice in a row.
 */
class Acknowledgements(private val random: Random = Random.Default) {
    private var last: String? = null

    fun next(language: LiveLanguage): String = pick(PHRASES.getValue(language))

    /** Said when the user says more while the session works: it waits for the turn under way, and says so. */
    fun waiting(language: LiveLanguage): String = pick(WAITING.getValue(language))

    private fun pick(all: List<String>): String {
        val choices = all.filter { it != last }.ifEmpty { all }
        return choices[random.nextInt(choices.size)].also { last = it }
    }

    companion object {
        val PHRASES = mapOf(
            LiveLanguage.EN to listOf(
                "Got it. I'll get back to you shortly.",
                "Okay, give me a moment.",
                "Heard you. Working on it.",
                "Sure, one moment.",
                "Got it. I'll be right back with an answer.",
                "On it. Back shortly.",
            ),
            LiveLanguage.DA to listOf(
                "Forstået. Jeg vender tilbage om lidt.",
                "Okay, giv mig et øjeblik.",
                "Jeg hørte dig. Jeg går i gang.",
                "Fint, et øjeblik.",
                "Modtaget. Jeg vender tilbage med et svar.",
                "Jeg er i gang. Tilbage om lidt.",
            ),
        )
        val WAITING = mapOf(
            LiveLanguage.EN to listOf(
                "I'll get to that when it's done with the current one.",
                "Noted. That comes next, once the current one is done.",
                "Got it. That waits until the current one is finished.",
            ),
            LiveLanguage.DA to listOf(
                "Det tager jeg, når den er færdig med det nuværende.",
                "Noteret. Det kommer bagefter, når det nuværende er færdigt.",
                "Modtaget. Det venter, til det nuværende er færdigt.",
            ),
        )
    }
}

/** What live chat says besides acknowledgements and replies. */
object LivePhrases {
    fun noAnswer(l: LiveLanguage) = if (l == LiveLanguage.DA) "Der kom intet svar." else "No answer came back."
    fun notSent(l: LiveLanguage) = if (l == LiveLanguage.DA) "Det blev ikke sendt." else "That wasn't sent."
    fun options(l: LiveLanguage) = if (l == LiveLanguage.DA) "Muligheder" else "Options"
    fun or(l: LiveLanguage) = if (l == LiveLanguage.DA) "eller" else "or"
    fun and(l: LiveLanguage) = if (l == LiveLanguage.DA) "og" else "and"
    fun restOnScreen(l: LiveLanguage) = if (l == LiveLanguage.DA) "Resten står i chatten." else "The rest is in the chat."
    fun problem(l: LiveLanguage) = if (l == LiveLanguage.DA) "Der gik noget galt." else "Something went wrong."
    fun stopped(l: LiveLanguage) = if (l == LiveLanguage.DA) "Jeg stoppede. Hvad vil du nu?" else "Stopped. What now?"
    fun next(l: LiveLanguage) = if (l == LiveLanguage.DA) "Det tager jeg bagefter." else "I'll take that next."

    /** Before a reply to messages that someone else sent the session: who. */
    fun about(names: List<String>, l: LiveLanguage): String {
        val list = if (names.size < 2) names.joinToString() else names.dropLast(1).joinToString(", ") + " ${and(l)} " + names.last()
        return when {
            l == LiveLanguage.DA && names.size > 1 -> "Om beskederne fra $list:"
            l == LiveLanguage.DA -> "Om beskeden fra $list:"
            names.size > 1 -> "About the messages from $list:"
            else -> "About the message from $list:"
        }
    }
}

/** A Claude reply made fit to say out loud: no Markdown, no code or tables, options read out briefly. */
object SpokenText {
    const val LIMIT = 700

    fun of(markdown: String, language: LiveLanguage, limit: Int = LIMIT): String {
        val said = mutableListOf<String>()
        ReplyParts.parse(markdown).forEach { part ->
            when (part) {
                is ReplyPart.Text -> said += prose(part.markdown)
                is ReplyPart.Choices -> said += options(part.options.map { it.label }, language)
            }
        }
        val text = said.filter { it.isNotBlank() }.joinToString(" ").replace(Regex("\\s+"), " ").trim()
        return shorten(text, limit, language)
    }

    /** [text] cut into sentences, each spoken on its own, so speech that was cut off can go again from where a sentence starts. */
    fun sentences(text: String): List<String> =
        text.split(Regex("(?<=[.!?…])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }

    fun options(labels: List<String>, language: LiveLanguage): String {
        val clean = labels.map { inline(it).trimEnd('.') }.filter { it.isNotBlank() }
        if (clean.isEmpty()) return ""
        val list = if (clean.size == 1) clean[0] else clean.dropLast(1).joinToString(", ") + " ${LivePhrases.or(language)} " + clean.last()
        return "${LivePhrases.options(language)}: $list."
    }

    private fun prose(markdown: String): String {
        val out = mutableListOf<String>()
        var inCode = false
        for (raw in markdown.lines()) {
            val t = raw.trim()
            if (t.startsWith("```")) { inCode = !inCode; continue }
            if (inCode || t.isEmpty() || t.startsWith("|") || t == "---" || t == "***" || t == "___") continue
            var line = t.replace(Regex("^#{1,6}\\s+"), "").replace(Regex("^>\\s?"), "")
            line = line.replace(Regex("^([-*+•]|\\d{1,3}[.)])\\s+(\\[[ xX]]\\s+)?"), "")
            line = inline(line)
            if (line.isBlank()) continue
            out += if (line.last() in ".!?:;") line else "$line."
        }
        return out.joinToString(" ")
    }

    private fun inline(s: String): String = s
        .replace(Regex("!?\\[([^]]*)]\\([^)]*\\)"), "$1")
        .replace(Regex("https?://\\S+"), "")
        .replace(Regex("`([^`]*)`"), "$1")
        .replace(Regex("\\*\\*(.+?)\\*\\*|__(.+?)__"), "$1$2")
        .replace(Regex("(?<![\\w*])\\*(?!\\s)(.+?)(?<!\\s)\\*(?![\\w*])"), "$1")
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun shorten(text: String, limit: Int, language: LiveLanguage): String {
        if (text.length <= limit) return text
        val cut = text.take(limit)
        val end = Regex("[.!?](\\s|$)").findAll(cut).lastOrNull()?.range?.first
        val kept = if (end != null && end > limit / 3) cut.substring(0, end + 1) else cut.substringBeforeLast(' ') + "…"
        return "$kept ${LivePhrases.restOnScreen(language)}"
    }
}

/**
 * Follows a session's transcript from where live chat joined it: every reply Claude adds, in order, whichever message
 * it answers, the user's or another's. Nothing is skipped when more is sent meanwhile. A reply to messages that all
 * came from someone else (another session, Mindmill, a factory) carries who they were from.
 */
class ReplyFollower {
    private var next = -1

    val following: Boolean get() = next >= 0

    /** Live chat joined with [count] messages there: only what comes after them is new. */
    fun start(count: Int) { next = count }

    fun reset() { next = -1 }

    /** A reply to say; [about] names who sent the messages it answers when none of them was the user's. */
    data class Reply(val item: ChatItem, val about: List<Sender> = emptyList())

    /** [items] is the whole transcript as the Mac has it. */
    fun follow(items: List<ChatItem>): List<Reply> {
        if (next < 0) return emptyList()
        if (next > items.size) next = items.size
        val out = mutableListOf<Reply>()
        for (i in next until items.size) {
            if (!says(items[i])) continue
            val previous = (i - 1 downTo 0).firstOrNull { says(items[it]) } ?: -1
            val asked = items.subList(previous + 1, i).filter { it.role == "user" }
            val about = if (asked.isNotEmpty() && asked.all { it.from != null }) asked.mapNotNull { it.from }.distinct() else emptyList()
            out += Reply(items[i], about)
        }
        next = items.size
        return out
    }

    private fun says(item: ChatItem) = (item.role == "assistant" && item.from == null) || item.role == "error"
}

/** What live chat asks of the phone and the Mac. */
interface LiveEffects {
    /** Keeps recognising speech, utterance after utterance, until [stopListening]. */
    fun startListening()
    fun stopListening()
    fun speak(text: String, utteranceId: String)
    fun stopSpeaking()
    /** Watches for the user talking over the phone; [strict] once the phone took something else for them. */
    fun startBargeInWatch(strict: Boolean)
    fun stopBargeInWatch()
    /** Sends what the user said to the session (or starts the session with it). */
    fun send(text: String)
    /** Stops what the session is doing. */
    fun stopSession()
    /** Calls [LiveChatMachine.pauseOver] after [ms], replacing any timer already running. */
    fun startSendTimer(ms: Long)
    fun cancelSendTimer()
    /** Calls [LiveChatMachine.confirmOver] after [ms]. */
    fun startConfirmTimer(ms: Long)
    fun cancelConfirmTimer()
    /** What the phone says besides Claude's replies (acknowledgements, notes), for the chat to show. */
    fun note(text: String)
}

/**
 * LISTENING: nothing is being worked on; what the user says becomes the next message. WAITING: the session works and
 * the microphone stays open, so the user can say more (it waits for the turn under way) or "stop". SPEAKING: a reply
 * is read out; talking over it stops it. PAUSED: another app has the audio.
 */
enum class LivePhase { IDLE, LISTENING, WAITING, SPEAKING, PAUSED }

/** A whole utterance that means "stop what you're doing", in English or Danish. */
object StopCommand {
    private val PHRASES = setOf(
        "stop", "stop it", "stop that", "stop now", "stop working", "please stop", "stop please", "cancel",
        "cancel that", "cancel it", "abort", "halt", "hold on stop",
        "stop det", "stop nu", "hold op", "hold så op", "annuller", "annullér", "afbryd", "afbryd det", "stop lige",
    )

    fun matches(text: String): Boolean {
        val t = text.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), " ").replace(Regex("\\s+"), " ").trim()
            .removePrefix("mindmill ").removePrefix("okay ").removePrefix("ok ").trim()
        return t in PHRASES
    }
}

/**
 * Talking live in a session. What the user says is collected until they pause ([PAUSE_MS] after the recogniser's
 * last result) and then sent, with a short acknowledgement; said while the session works, it is sent too and waits
 * there for the turn under way, which the acknowledgement says. Replies are read out sentence by sentence as they
 * come, each after what is being said, with the recogniser off (it would hear the phone) and a detector watching
 * for the user talking over it. A sound stops the speech and listens: words within [CONFIRM_MS] are the user
 * barging in, and the rest of that reply is left to the chat; no words, and speech goes on from the start of the
 * sentence that was cut. Losing the audio to another app pauses the same way and resumes there. Everything runs on
 * one thread.
 */
class LiveChatMachine(
    private val fx: LiveEffects,
    private val acknowledgements: Acknowledgements = Acknowledgements(),
    private val onPhase: (LivePhase) -> Unit = {},
) {
    var phase = LivePhase.IDLE
        private set(value) {
            if (field != value) { field = value; onPhase(value) }
        }

    var language = LiveLanguage.EN

    /** What has been heard and not sent yet. */
    var draft = ""
        private set

    /** The session works (on something said here or not): what is said now waits for it. */
    var working = false
        private set

    private data class Line(val id: String, val text: String, val kind: String, val group: Int)

    private var hearing = false
    private var checking = false
    private var muted = false
    private var watching = false
    private var listening = false
    private var falseAlarms = 0
    private var n = 0
    private var groups = 0
    private val lines = ArrayDeque<Line>()
    private val held = mutableListOf<Line>()

    /** Sentences handed to speech and not finished; the first is being said. */
    val queued: Int get() = lines.size

    /** Speech stopped for a sound, and it listens whether that was the user. */
    val checkingBargeIn: Boolean get() = checking

    fun start() {
        reset()
        phase = LivePhase.LISTENING
        listen()
    }

    /** The recogniser has words for the utterance in progress. */
    fun partial(text: String) {
        if (checking && text.isNotBlank()) confirmBargeIn()
        if (!collecting() || text.isBlank()) return
        hearing = true
        fx.cancelSendTimer()
    }

    /** One utterance recognised. */
    fun heard(text: String) {
        if (checking) {
            if (text.isBlank()) { falseAlarm(); return }
            confirmBargeIn()
        }
        if (!collecting()) return
        hearing = false
        val t = text.trim()
        if (t.isEmpty()) { heardNothing(); return }
        if (draft.isEmpty() && StopCommand.matches(t)) {
            if (working) stopWork()
            return
        }
        draft = if (draft.isEmpty()) t else "$draft $t"
        fx.startSendTimer(PAUSE_MS)
    }

    /** The recogniser stopped without words (silence, or nothing it could make out). */
    fun heardNothing() {
        if (checking) { falseAlarm(); return }
        if (!collecting()) return
        hearing = false
        if (draft.isNotEmpty()) fx.startSendTimer(PAUSE_MS) else speakHeld()
    }

    /** The pause after the last utterance is long enough: send what was heard. */
    fun pauseOver() {
        if (hearing || checking) return
        sendDraft()
    }

    /** The send button: send what was heard now, with [extra] (the words still being recognised). */
    fun sendNow(extra: String = "") {
        if (checking) confirmBargeIn()
        if (!collecting()) return
        val e = extra.trim()
        if (e.isNotEmpty()) draft = if (draft.isEmpty()) e else "$draft $e"
        hearing = false
        sendDraft()
    }

    /** The user threw away what was heard. */
    fun discardDraft() {
        fx.cancelSendTimer()
        draft = ""
        speakHeld()
    }

    /** What failed to go back to the Mac's session (none yet), to send again with the rest. */
    fun giveBack(text: String) {
        if (phase == LivePhase.IDLE || text.isBlank()) return
        draft = if (draft.isEmpty()) text else "$text $draft"
    }

    /** Something Claude said, ready to speak after whatever is being said. Held while the user talks. */
    fun reply(text: String) {
        if (muted || text.isBlank() || phase == LivePhase.IDLE) return
        val group = ++groups
        val said = SpokenText.sentences(text).ifEmpty { listOf(text) }.map { Line(id("reply"), it, "reply", group) }
        if (phase == LivePhase.PAUSED || checking || hearing || draft.isNotEmpty()) {
            held += said
            return
        }
        said.forEach(::speakLine)
    }

    /** A note of the phone's own, said and shown. */
    fun notice(text: String) {
        if (phase == LivePhase.IDLE || phase == LivePhase.PAUSED || text.isBlank()) return
        say("note", text)
    }

    /** Whether the session works, as the Mac last said (or a message is on its way). */
    fun sessionWorking(busy: Boolean) {
        if (busy) {
            if (working) return
            working = true
            if (phase == LivePhase.LISTENING) phase = LivePhase.WAITING
            return
        }
        muted = false
        if (!working) return
        working = false
        if (phase == LivePhase.WAITING) phase = LivePhase.LISTENING
    }

    /** Sending failed: say so; the message stays in the chat to send again. */
    fun failed(message: String) {
        if (phase == LivePhase.IDLE || phase == LivePhase.PAUSED) return
        say("note", message)
    }

    fun utteranceDone(id: String) {
        val at = lines.indexOfFirst { it.id == id }
        if (at < 0) return
        repeat(at + 1) { lines.removeFirst() }
        if (lines.isNotEmpty() || checking) return
        stopWatch()
        falseAlarms = 0
        if (phase == LivePhase.SPEAKING) {
            phase = if (working) LivePhase.WAITING else LivePhase.LISTENING
            listen()
        }
    }

    /** The stop button while it speaks: stop reading and listen. Later replies are read as usual. */
    fun stopSpeaking() {
        if (phase != LivePhase.SPEAKING && !checking) return
        fx.stopSpeaking()
        endCheck()
        lines.clear()
        stopWatch()
        falseAlarms = 0
        phase = if (working) LivePhase.WAITING else LivePhase.LISTENING
        listen()
    }

    /** The detector heard something while the phone spoke: stop, and listen whether it is the user. */
    fun soundWhileSpeaking() {
        if (phase != LivePhase.SPEAKING || checking) return
        checking = true
        fx.stopSpeaking()
        stopWatch()
        phase = if (working) LivePhase.WAITING else LivePhase.LISTENING
        listen()
        fx.startConfirmTimer(CONFIRM_MS)
    }

    /** No words came while checking: it was the phone's own voice or a noise. */
    fun confirmOver() {
        if (checking) falseAlarm()
    }

    /** "Stop", said or tapped, while the session works: stop it and say so; nothing more of that turn is read. */
    fun stopWork() {
        if (!working || phase == LivePhase.IDLE || phase == LivePhase.PAUSED) return
        fx.stopSession()
        working = false
        muted = true
        held.clear()
        fx.cancelSendTimer()
        endCheck()
        draft = ""
        if (lines.isNotEmpty()) {
            fx.stopSpeaking()
            lines.clear()
        }
        phase = LivePhase.WAITING
        say("note", LivePhrases.stopped(language))
    }

    /** Another app took the audio: stop where it is, keeping what is left to say. */
    fun pause() {
        if (phase == LivePhase.IDLE || phase == LivePhase.PAUSED) return
        fx.stopSpeaking()
        silence()
        stopWatch()
        fx.cancelSendTimer()
        endCheck()
        hearing = false
        phase = LivePhase.PAUSED
    }

    /** The audio is back: say again from the start of the sentence that was cut, then the rest. */
    fun resume() {
        if (phase != LivePhase.PAUSED) return
        phase = if (working) LivePhase.WAITING else LivePhase.LISTENING
        falseAlarms = 0
        sayAgain()
        if (lines.isEmpty()) listen()
        if (draft.isNotEmpty()) fx.startSendTimer(PAUSE_MS) else speakHeld()
    }

    fun end() {
        if (phase == LivePhase.IDLE) return
        fx.stopSpeaking()
        silence()
        stopWatch()
        fx.cancelSendTimer()
        endCheck()
        reset()
        phase = LivePhase.IDLE
    }

    private fun collecting() = phase == LivePhase.LISTENING || phase == LivePhase.WAITING

    private fun confirmBargeIn() {
        endCheck()
        falseAlarms = 0
        val cut = lines.firstOrNull()?.group
        held.addAll(0, lines.filter { it.kind == "reply" && it.group != cut })
        lines.clear()
    }

    private fun falseAlarm() {
        endCheck()
        falseAlarms++
        hearing = false
        if (lines.isEmpty()) {
            falseAlarms = 0
            speakHeld()
            return
        }
        sayAgain()
        speakHeld()
    }

    private fun endCheck() {
        if (!checking) return
        checking = false
        fx.cancelConfirmTimer()
    }

    private fun sayAgain() {
        val again = lines.toList()
        lines.clear()
        again.forEach { speakLine(it.copy(id = id(it.kind))) }
    }

    private fun sendDraft() {
        fx.cancelSendTimer()
        val text = draft.trim()
        draft = ""
        if (text.isEmpty()) { speakHeld(); return }
        val waits = working
        working = true
        muted = false
        fx.send(text)
        if (phase != LivePhase.SPEAKING) phase = LivePhase.WAITING
        say("ack", if (waits) acknowledgements.waiting(language) else acknowledgements.next(language))
        speakHeld()
    }

    private fun speakHeld() {
        if (held.isEmpty() || phase == LivePhase.PAUSED || phase == LivePhase.IDLE) return
        val all = held.toList()
        held.clear()
        all.forEach(::speakLine)
    }

    private fun say(kind: String, text: String) {
        fx.note(text)
        speakLine(Line(id(kind), text, kind, ++groups))
    }

    private fun speakLine(line: Line) {
        if (checking) {
            lines += line
            return
        }
        if (phase != LivePhase.SPEAKING) {
            silence()
            phase = LivePhase.SPEAKING
        }
        if (!watching && falseAlarms < MAX_FALSE_ALARMS) {
            watching = true
            fx.startBargeInWatch(strict = falseAlarms > 0)
        }
        lines += line
        fx.speak(line.text, line.id)
    }

    private fun id(kind: String) = "$kind:${n++}"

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
        hearing = false
        fx.stopListening()
    }

    private fun reset() {
        working = false
        muted = false
        hearing = false
        checking = false
        listening = false
        falseAlarms = 0
        draft = ""
        lines.clear()
        held.clear()
    }

    companion object {
        /** How long a pause after the last utterance sends the message (the recogniser has waited ~1.5 s already). */
        const val PAUSE_MS = 1_600L
        /** How long after stopping for a sound words have to come for it to be the user talking. */
        const val CONFIRM_MS = 1_500L
        /** False alarms in one stretch of speech after which it stops watching (the stop button still works). */
        const val MAX_FALSE_ALARMS = 2
    }
}
