package dk.langkilde.mindmill.remote

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.net.Socket
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedTrustManager

/**
 * Finds a Mindmill by name or address, for networks Bonjour doesn't cross (Tailscale): it notes the certificate the
 * machine shows, without trusting anything else, and asks `join.challenge` for its name and owner. Pairing or joining
 * afterwards pins that certificate, and needs the Mac's code or the owner's yes as before.
 */
object MindmillProbe {
    /** `host`, `host:port` or `[v6]:port` as typed; null when it isn't an address at all. */
    fun parseTarget(text: String): Pair<String, Int>? {
        val t = text.trim().removePrefix("wss://").removePrefix("https://").trimEnd('/')
        if (t.isEmpty() || t.any { it.isWhitespace() }) return null
        if (t.startsWith("[")) {
            val host = t.substringAfter('[').substringBefore(']')
            val port = t.substringAfter("]:", "").toIntOrNull()
            return host.takeIf { it.isNotEmpty() }?.let { it to (port ?: DEFAULT_PORT) }
        }
        if (t.count { it == ':' } == 1) {
            val port = t.substringAfter(':').toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            return t.substringBefore(':') to port
        }
        return t to DEFAULT_PORT
    }

    /** The Mindmill at [host], or null with why not. */
    suspend fun ask(host: String, port: Int = DEFAULT_PORT): Result<MindmillLink> {
        val seen = SeeingTrustManager()
        val client = OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .sslSocketFactory(SSLContext.getInstance("TLS").apply { init(null, arrayOf(seen), null) }.socketFactory, seen)
            .hostnameVerifier { _, _ -> true }
            .build()
        val rpc = RpcChannel()
        val opened = CompletableDeferred<Unit>()
        val url = "wss://${if (':' in host) "[$host]" else host}:$port/"
        val ws = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { opened.complete(Unit) }
            override fun onMessage(webSocket: WebSocket, text: String) = rpc.onText(text)
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                opened.completeExceptionally(t)
                rpc.failAll("The connection to $host closed.")
            }
        })
        try {
            val ok = withTimeoutOrNull(6_000) { runCatching { opened.await() }.isSuccess } ?: false
            val fp = seen.fingerprint
            if (!ok || fp == null) {
                return Result.failure(RemoteException(ErrorCodes.FAILED, "No Mindmill answered at $host. Check the name, that Mindmill runs there with Remote on, and that both are on Tailscale."))
            }
            rpc.sender = { text -> ws.send(text) }
            val challenge: JsonObject? = runCatching { rpc.call("join.challenge", EmptyJson, 6_000) }.getOrNull()
            return Result.success(linkFrom(fp, challenge, host, port))
        } finally {
            ws.close(1000, null)
            client.dispatcher.executorService.shutdown()
        }
    }

    /** What a Mindmill asked directly said about itself; an older one without `join.challenge` is named by its host. */
    fun linkFrom(fingerprint: String, challenge: JsonObject?, host: String, port: Int): MindmillLink {
        val fp = fingerprint.lowercase()
        return MindmillLink(
            MindmillLink.idOf(fp), challenge?.string("name")?.ifBlank { null } ?: host.substringBefore('.'),
            challenge?.obj("owner")?.string("name").orEmpty(), null, listOf(host), port, fp,
            joining = when (challenge?.bool("joining")) { true -> "on"; false -> "off"; null -> null },
            pairing = challenge?.string("pairing"),
        )
    }

    const val DEFAULT_PORT = 7878
}

/** Accepts any certificate and remembers the first one's fingerprint: only for [MindmillProbe]. */
private class SeeingTrustManager : X509ExtendedTrustManager() {
    @Volatile var fingerprint: String? = null

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("No certificate")
        if (fingerprint == null) fingerprint = PinnedTrustManager.sha256Hex(leaf.encoded)
    }
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = checkServerTrusted(chain, authType)
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = checkServerTrusted(chain, authType)
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = throw CertificateException("Not used")
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = checkClientTrusted(chain, authType)
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = checkClientTrusted(chain, authType)
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}
