package dk.langkilde.mindmill.remote

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

/** The phone's own Mindmill identity: a P-256 key in the Keystore, and the name and email it goes by. */
interface PersonSigner {
    /** SubjectPublicKeyInfo DER, base64. */
    val publicKey: String
    val name: String
    val email: String
    /** A DER ECDSA (SHA-256) signature, base64. */
    fun sign(data: ByteArray): String
}

sealed interface GuestState {
    data object Idle : GuestState
    data object Connecting : GuestState
    /** Waiting for the owner; [words] to compare with theirs. */
    data class Pending(val words: String) : GuestState
    data object Admitted : GuestState
    data class Denied(val message: String) : GuestState
    data class Failed(val message: String) : GuestState

    val title: String get() = when (this) {
        Idle -> "Not connected"
        Connecting -> "Connecting…"
        is Pending -> "Waiting for the owner to let you in. Your words: $words"
        Admitted -> "Connected"
        is Denied -> message
        is Failed -> message
    }
}

/** Who the owner is, as the Mindmill said when it let the phone in. */
data class GuestWelcome(val ownerName: String, val ownerWords: String, val youAreOwner: Boolean, val via: String) {
    companion object {
        fun parse(o: JsonObject) = GuestWelcome(o.obj("owner").string("name") ?: "", o.obj("owner").string("words") ?: "",
            o.obj("you").bool("owner") ?: false, o.obj("you").string("via") ?: "")
    }
}

/**
 * One connection to someone else's Mindmill, as a guest: it joins with the phone's key on every connection (no
 * token), keeps the factories shared with the phone, and reconnects while wanted.
 */
class GuestConnection(
    link: MindmillLink,
    private val signer: () -> PersonSigner?,
    private val deviceName: String,
    private val scope: CoroutineScope,
    private val onLinkChanged: (MindmillLink) -> Unit,
    private val ask: suspend (String) -> Boolean,
) {
    val rpc = RpcChannel()
    val actions = ActionRunner({ m, p -> rpc.call(m, p) }, ask)

    private val _link = MutableStateFlow(link)
    val link: StateFlow<MindmillLink> = _link

    private val _state = MutableStateFlow<GuestState>(GuestState.Idle)
    val state: StateFlow<GuestState> = _state

    private val _welcome = MutableStateFlow<GuestWelcome?>(null)
    val welcome: StateFlow<GuestWelcome?> = _welcome

    private val _factories = MutableStateFlow<List<SharedFactory>>(emptyList())
    val factories: StateFlow<List<SharedFactory>> = _factories

    private var job: Job? = null
    private var socket: WebSocket? = null
    private var wanted = false

    init {
        rpc.addEventListener { e ->
            scope.launch {
                when (e.name) {
                    "join.decided" -> applyAnswer(e.data)
                    "factory.changed", "factories.changed" -> refresh()
                }
            }
        }
    }

    fun update(l: MindmillLink) { _link.value = l }

    fun connect() {
        wanted = true
        if (job?.isActive == true) return
        job = scope.launch { loop() }
    }

    fun disconnect() {
        wanted = false
        job?.cancel()
        job = null
        close()
        _state.value = GuestState.Idle
    }

    private suspend fun loop() {
        var attempt = 0
        while (wanted) {
            _state.value = GuestState.Connecting
            val result = runCatching { joinOnce() }
            val s = _state.value
            if (s is GuestState.Denied || !wanted) return
            if (result.isSuccess && (s == GuestState.Admitted || s is GuestState.Pending)) {
                attempt = 0
                closed?.await()
                if (!wanted) return
                _state.value = GuestState.Failed("Lost the connection to ${link.value.name}.")
            } else if (_state.value !is GuestState.Failed) {
                _state.value = GuestState.Failed(result.exceptionOrNull()?.userMessage()
                    ?: "Couldn't reach ${link.value.name}. It may be off, asleep or on another network.")
            }
            close()
            delay(BACKOFF_MS[attempt.coerceAtMost(BACKOFF_MS.lastIndex)])
            attempt++
        }
    }

    private var closed: CompletableDeferred<Unit>? = null

    private suspend fun joinOnce() {
        val me = signer() ?: run {
            _state.value = GuestState.Failed("This phone has no Mindmill key yet.")
            return
        }
        val l = link.value
        if (!open(l)) {
            _state.value = GuestState.Failed("Couldn't reach ${l.name}. It may be off, asleep or on another network.")
            return
        }
        val challenge = rpc.call("join.challenge", EmptyJson, 8_000)
        if (challenge.bool("joining") == false) {
            wanted = false
            _state.value = GuestState.Denied("${challenge.obj("owner").string("name") ?: l.name} doesn't take other people's Mindmills now.")
            return
        }
        val nonce = challenge.string("nonce") ?: ""
        val answer = rpc.call("join", jsonOf(
            "person" to jsonOf("name" to me.name, "email" to me.email, "key" to me.publicKey),
            "device" to deviceName, "platform" to PLATFORM,
            "signature" to me.sign(JoinProof.message(nonce, l.fingerprint)),
            "invite" to l.invite,
        ), 15_000)
        applyAnswer(answer)
    }

    private suspend fun applyAnswer(a: JsonObject) {
        when (a.string("status")) {
            "admitted" -> {
                _welcome.value = GuestWelcome.parse(a)
                _state.value = GuestState.Admitted
                val l = link.value
                val owner = _welcome.value?.ownerName.orEmpty()
                if (l.invite != null || (owner.isNotBlank() && owner != l.owner)) {
                    val next = l.copy(invite = null, owner = owner.ifBlank { l.owner })
                    _link.value = next
                    onLinkChanged(next)
                }
                refresh()
            }
            "pending" -> _state.value = GuestState.Pending(a.string("words") ?: "")
            else -> {
                wanted = false
                _state.value = GuestState.Denied(a.string("message") ?: "${link.value.name} didn't let you in.")
                close()
            }
        }
    }

    suspend fun refresh() {
        if (_state.value != GuestState.Admitted) return
        runCatching { rpc.call("factories.shared") }.getOrNull()?.let { r ->
            _factories.value = r.objects("factories").mapNotNull(SharedFactory::parse)
        }
    }

    private suspend fun open(l: MindmillLink): Boolean {
        val tm = runCatching { PinnedTrustManager(l.fingerprint) }.getOrNull() ?: return false
        val client = OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .sslSocketFactory(tm.socketFactory(), tm)
            .hostnameVerifier { _, _ -> true }
            .build()
        for (host in l.hosts) {
            val opened = CompletableDeferred<Unit>()
            val ended = CompletableDeferred<Unit>()
            val listener = object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { opened.complete(Unit) }
                override fun onMessage(webSocket: WebSocket, text: String) { if (socket === webSocket) rpc.onText(text) }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { end(webSocket) }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    opened.completeExceptionally(t)
                    end(webSocket)
                }
                private fun end(ws: WebSocket) {
                    if (socket === ws) rpc.failAll("The connection to ${l.name} closed.")
                    ended.complete(Unit)
                }
            }
            val url = "wss://${if (':' in host) "[$host]" else host}:${l.port}/"
            val ws = client.newWebSocket(Request.Builder().url(url).build(), listener)
            socket = ws
            val ok = withTimeoutOrNull(4_000) { runCatching { opened.await() }.isSuccess } ?: false
            if (ok) {
                rpc.sender = { text -> ws.send(text) }
                closed = ended
                return true
            }
            ws.cancel()
            if (socket === ws) socket = null
        }
        return false
    }

    private fun close() {
        val ws = socket ?: return
        socket = null
        rpc.failAll("Disconnected.")
        ws.close(1000, null)
        closed?.complete(Unit)
    }

    /** Runs one of the owner's actions; a refusal or failure throws its sentence. */
    suspend fun run(name: String, params: JsonObject = EmptyJson): ActionOutcome {
        val o = actions.run(name, params)
        if (o.status == ActionOutcome.Status.FAILED) throw RemoteException(ErrorCodes.FAILED, o.speech.ifBlank { "That didn't work." })
        if (name != "factory.board") refresh()
        return o
    }

    fun factory(id: String) = _factories.value.firstOrNull { it.id == id }

    companion object {
        private val BACKOFF_MS = longArrayOf(2_000, 5_000, 10_000, 30_000, 60_000)
    }
}
