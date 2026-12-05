package dk.langkilde.mindmill.remote

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject

/**
 * Who sent a message that is neither the user's nor Claude's (`from{name, kind}`): another session, the overview,
 * Mindmill itself, a factory, live voice, the command line, or a person the user shares a factory with. A kind the
 * phone doesn't know yet is drawn as a session.
 */
data class Sender(val name: String, val kind: String) {
    companion object {
        fun parse(o: JsonObject?): Sender? {
            val name = o.string("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return Sender(name, o.string("kind").orEmpty())
        }

        /**
         * The sender and the message of a line from a Mac that doesn't send `from`, as its `CrewMessage.split`:
         * `✉ <label>\n<text>`, the older `✉ <label>: <text>`, or `[From <label>]` as Claude reads it. Null for anything
         * else, and for the user's own words passed on through a lead (`[From you, …]`).
         */
        fun split(text: String): Pair<String, String>? {
            if (text.startsWith("[From ")) {
                val close = text.indexOf(']')
                if (close < 0) return null
                val label = text.substring(6, close)
                if (label.isEmpty() || label.lowercase().startsWith("you")) return null
                return label to text.substring(close + 1).trim()
            }
            if (!text.startsWith("✉ ")) return null
            val rest = text.substring(2)
            val nl = rest.indexOf('\n')
            if (nl >= 0) return rest.substring(0, nl) to rest.substring(nl + 1)
            rest.indexOf("(lead): ").takeIf { it >= 0 }?.let { return rest.substring(0, it) + "(lead)" to rest.substring(it + 8) }
            rest.indexOf(": ").takeIf { it >= 0 }?.let { return rest.substring(0, it) to rest.substring(it + 2) }
            return rest to ""
        }

        /** The label of an old sender line as the Mac names it: "Overview", "Mindmill", "Session “Login” (lead)". */
        fun name(label: String): String = when {
            label == "the overview session" -> "Overview"
            label == "the Mindmill app" -> "Mindmill"
            label == "the command line" -> "The command line"
            label.endsWith(" (lead)") -> "Session “${label.dropLast(7)}” (lead)"
            label.startsWith("the ") -> label.replaceFirstChar { it.uppercase() }
            else -> "Session “$label”"
        }

        fun kind(label: String): String {
            val l = label.lowercase()
            return when {
                label == "the overview session" -> "overview"
                label == "the Mindmill app" -> "app"
                label == "the command line" -> "cli"
                l.startsWith("the ") && "factory" in l -> "factory"
                l.startsWith("the ") && "voice" in l -> "voice"
                else -> "session"
            }
        }

        fun of(label: String) = Sender(name(label), kind(label))
    }
}

/**
 * One message of a session. [from] says who sent it when that wasn't the user or Claude, and [body] is the message
 * without the sender line older Macs start [text] with. [spoken] was said out loud. [local] is the phone's own (what
 * live chat said besides Claude's replies) and never reaches the Mac. A [pending] message is on its way; a [failed]
 * one didn't get there and can be sent again by its [key].
 */
data class ChatItem(
    val role: String,
    val text: String,
    val pending: Boolean = false,
    val from: Sender? = null,
    val body: String = text,
    val spoken: Boolean = false,
    val local: Boolean = false,
    val failed: Boolean = false,
    val key: Long? = null,
) {
    companion object {
        fun parse(o: JsonObject): ChatItem {
            val role = o.string("role") ?: "status"
            val text = o.string("text").orEmpty()
            val sent = Sender.parse(o.obj("from"))
            val line = if (sent != null || role == "user") Sender.split(text) else null
            return ChatItem(
                role = role,
                text = text,
                from = sent ?: line?.let { Sender.of(it.first) },
                body = o.string("body") ?: line?.second ?: text,
                spoken = o.bool("spoken") == true,
            )
        }
    }
}

/**
 * A session's messages as the phone has them, kept in step with `session.get` and `since`. When the Mac's count
 * goes down (the session was cleared or replaced) it starts over. Messages the user just sent show at once and
 * give way to the Mac's copy when it arrives; one that failed stays, marked, until it is sent again or removed. The
 * phone's own notes sit after what was there when they were added.
 */
class ChatLog {
    private data class Pending(val key: Long, val text: String, val spoken: Boolean, val failed: Boolean = false)

    /** After the first [count] confirmed messages, or right after the pending message [after]. */
    private data class Note(val text: String, val count: Int, val after: Long? = null)

    private var confirmed: List<ChatItem> = emptyList()
    private var pending: List<Pending> = emptyList()
    private var notes: List<Note> = emptyList()
    private var keys = 0L

    val items: List<ChatItem>
        get() {
            val out = ArrayList<ChatItem>(confirmed.size + pending.size + notes.size)
            val placed = notes.filter { it.after == null }.groupBy { minOf(it.count, confirmed.size) }
            for (i in 0..confirmed.size) {
                placed[i]?.forEach { out += note(it) }
                if (i < confirmed.size) out += confirmed[i]
            }
            pending.forEach { p ->
                out += ChatItem("user", p.text, pending = true, spoken = p.spoken, failed = p.failed, key = p.key)
                notes.filter { it.after == p.key }.forEach { out += note(it) }
            }
            return out
        }

    /** What the Mac has, without what the phone shows besides. */
    val confirmedItems: List<ChatItem> get() = confirmed

    private fun note(n: Note) = ChatItem("status", n.text, local = true)

    var busy = false
        private set
    var title: String? = null
        private set
    var state: String = ""
        private set
    var scope: String? = null
        private set
    var space: String = ""
        private set
    /** Messages that wait for the turn running now (`session.queued`); 0 from older Macs. */
    var queued: Int = 0
        private set
    /** The session as `sessions.list` lists it, from the last answer. */
    var session: JsonObject? = null
        private set
    /** What Claude was refused in its last turn (`state` blocked), when the Mac says. */
    var denials: List<String> = emptyList()
        private set
    /** What the session suggests adding to the knowledge base, waiting for the user. */
    var suggestions: List<Suggestion> = emptyList()
        private set

    /** What to pass as `since` next. */
    val since get() = confirmed.size

    /**
     * Applies a `session.get` answer asked with `since` = [askedSince]. True when the Mac has fewer messages than
     * that (the session was cleared): fetch again with `since` 0.
     */
    fun apply(result: JsonObject, askedSince: Int): Boolean {
        val total = result.int("count")
        result.obj("session")?.let { s ->
            session = s
            busy = s.bool("busy") == true
            s.string("title")?.let { title = it }
            state = s.string("state").orEmpty()
            scope = s.string("scope")
            space = s.string("space").orEmpty()
            queued = s.int("queued") ?: 0
        }
        denials = result.strings("denials")
        suggestions = Suggestion.list(result)
        if (askedSince > 0 && total != null && total < askedSince) return true
        val fresh = result.objects("items").map(ChatItem::parse)
        val kept = if (askedSince == 0) emptyList() else confirmed.take(askedSince)
        confirmed = kept + fresh
        val left = pending.toMutableList()
        fresh.forEachIndexed { k, item ->
            if (item.role != "user" || item.from != null) return@forEachIndexed
            val i = left.indexOfFirst { it.text.trim() == item.body.trim() }
            if (i < 0) return@forEachIndexed
            val p = left.removeAt(i)
            notes = notes.map { if (it.after == p.key) Note(it.text, kept.size + k + 1) else it }
        }
        pending = left
        return false
    }

    /** `session.changed` says how many there are: is a fetch needed? */
    fun isBehind(count: Int?): Boolean = count == null || count != confirmed.size

    /** A message on its way, shown at once; the key it is known by until the Mac's copy arrives. */
    fun addPending(text: String, spoken: Boolean = false): Long {
        val key = ++keys
        pending = pending + Pending(key, text, spoken)
        return key
    }

    fun dropPending(text: String) {
        pending.lastOrNull { it.text == text }?.let { dropPending(it.key) }
    }

    fun dropPending(key: Long) {
        if (pending.none { it.key == key }) return
        pending = pending.filter { it.key != key }
        notes = notes.map { if (it.after == key) Note(it.text, confirmed.size) else it }
    }

    fun failPending(key: Long) {
        pending = pending.map { if (it.key == key) it.copy(failed = true) else it }
    }

    /** A failed message goes again: its text and whether it was said, or null when it is gone. */
    fun retryPending(key: Long): Pair<String, Boolean>? {
        val p = pending.firstOrNull { it.key == key } ?: return null
        pending = pending.map { if (it.key == key) it.copy(failed = false) else it }
        return p.text to p.spoken
    }

    /** Something the phone said or noticed, shown after everything there now. */
    fun note(text: String) {
        notes = notes + Note(text, confirmed.size, pending.lastOrNull()?.key)
    }

    fun reset() {
        confirmed = emptyList()
        pending = emptyList()
        notes = emptyList()
        busy = false
        state = ""
        title = null
        scope = null
        space = ""
        queued = 0
        session = null
        denials = emptyList()
        suggestions = emptyList()
    }
}

/**
 * One session's transcript, shared by every screen that shows it and by live chat, so what is typed or said shows
 * in all of them at once. Loads with `session.get` and `since`, sends with `session.send`; [version] moves on every
 * change, and listeners hear of it right away. Use it on the main thread.
 */
class SessionChat(val id: String, private val call: suspend (String, JsonObject) -> JsonObject) {
    val log = ChatLog()
    private val lock = Mutex()
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version
    private val listeners = mutableListOf<() -> Unit>()
    private var waiting: CompletableDeferred<Unit>? = null

    var loaded = false
        private set
    /** Why the last fetch failed, or null. */
    var problem: String? = null
        private set

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    /** Fetches what is new. Asked again before a fetch has started, it waits for that one instead of making another. */
    suspend fun fetch() {
        waiting?.let { return it.await() }
        val mine = CompletableDeferred<Unit>()
        waiting = mine
        try {
            fetchNow(mine)
        } finally {
            if (waiting === mine) waiting = null
            mine.complete(Unit)
        }
        changed()
    }

    private suspend fun fetchNow(mine: CompletableDeferred<Unit>) {
        lock.withLock {
            if (waiting === mine) waiting = null
            try {
                val since = log.since
                val r = call("session.get", jsonOf("id" to id, "since" to since))
                if (log.apply(r, since)) log.apply(call("session.get", jsonOf("id" to id, "since" to 0)), 0)
                problem = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = e.userMessage()
            }
            loaded = true
        }
    }

    /** Shows [text] as on its way at once; [deliver] sends it. */
    fun queue(text: String, spoken: Boolean = false): Long = log.addPending(text, spoken).also { changed() }

    /**
     * Sends the queued message [key] with `session.send` and fetches what follows. When it fails, a spoken message
     * (or one sent again, [keep]) stays in the chat, marked, to send again; a typed one leaves it, for its message
     * box to take back. Throws what went wrong.
     */
    suspend fun deliver(key: Long, text: String, spoken: Boolean, keep: Boolean = spoken) {
        try {
            call("session.send", jsonOf("id" to id, "text" to text, "spoken" to (if (spoken) true else null)))
        } catch (e: Exception) {
            if (keep && e !is CancellationException) log.failPending(key) else log.dropPending(key)
            changed()
            throw e
        }
        fetch()
    }

    suspend fun send(text: String, spoken: Boolean = false) = deliver(queue(text, spoken), text, spoken)

    /** Sends a message that failed again. */
    suspend fun resend(key: Long) {
        val (text, spoken) = log.retryPending(key) ?: return
        changed()
        deliver(key, text, spoken, keep = true)
    }

    /** Takes a message that failed out of the chat. */
    fun discard(key: Long) {
        log.dropPending(key)
        changed()
    }

    fun note(text: String) {
        if (text.isBlank()) return
        log.note(text)
        changed()
    }

    private fun changed() {
        _version.value += 1
        listeners.toList().forEach { it() }
    }
}

/**
 * The session transcripts open on the phone: one per session while something shows or follows it, and the last few
 * after that, so a message that failed or a note from live chat is still there on coming back.
 */
class SessionChats(private val call: suspend (String, JsonObject) -> JsonObject, private val keep: Int = 8) {
    private val open = mutableMapOf<String, SessionChat>()
    private val holders = mutableMapOf<String, Int>()
    private val recent = ArrayDeque<String>()

    fun acquire(id: String): SessionChat {
        holders[id] = (holders[id] ?: 0) + 1
        recent.remove(id)
        return open.getOrPut(id) { SessionChat(id, call) }
    }

    fun release(id: String) {
        val n = (holders[id] ?: return) - 1
        if (n > 0) {
            holders[id] = n
            return
        }
        holders.remove(id)
        recent.remove(id)
        recent.addLast(id)
        while (recent.size > keep) open.remove(recent.removeFirst())
    }

    operator fun get(id: String): SessionChat? = open[id]
}
