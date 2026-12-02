package dk.langkilde.mindmill.remote

import kotlinx.serialization.json.JsonObject
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * A computer on the user's tailnet, as a Mac listed it (`network.nearby` → `computers`) or offered to pair from.
 * Bonjour doesn't cross Tailscale, so the phone asks these itself for a Mindmill each time the app opens.
 */
data class TailnetComputer(val name: String, val hosts: List<String>) {
    fun toJson(): JsonObject = jsonOf("name" to name, "hosts" to hosts)

    companion object {
        fun fromJson(o: JsonObject): TailnetComputer? {
            val hosts = o.strings("hosts").filter { it.isNotBlank() }.ifEmpty { return null }
            return TailnetComputer(o.string("name") ?: hosts.first(), hosts)
        }
    }
}

/**
 * A Mac showing its pairing code told the phone it wants to pair (`PairingOffer` on the Mac): where it is and the
 * certificate to pin. The code isn't in it; the user types it from the Mac's screen.
 */
data class PairOffer(val link: MindmillLink, val expiresAt: Long) {
    fun live(now: Long) = now < expiresAt

    companion object {
        const val PORT = 7879

        /** One line from a Mac; null when it isn't a pairing offer. */
        fun parse(line: String, now: Long): PairOffer? {
            val o = runCatching { parseJsonObject(line.trim()) }.getOrNull() ?: return null
            if (o.string("kind") != "mindmill.pair") return null
            val fp = o.string("fp")?.let(PairingInvite::normalizeFingerprint) ?: return null
            val hosts = o.strings("hosts").filter { it.isNotBlank() }.ifEmpty { return null }
            val port = o.int("port")?.takeIf { it in 1..65535 } ?: return null
            val left = (o.int("expiresIn") ?: 600).coerceIn(0, 3600)
            val link = MindmillLink(MindmillLink.idOf(fp), o.string("name")?.ifBlank { null } ?: "Mac", o.string("owner").orEmpty(), null, hosts, port, fp,
                pairing = if (o.bool("open") == true) "open" else "code")
            return PairOffer(link, now + left * 1000L)
        }

        /** Tailscale's own addresses (100.64.0.0/10 and fd7a:115c:a1e0::/48): offers come from nowhere else. */
        fun fromTailnet(a: InetAddress): Boolean = when (a) {
            is Inet4Address -> a.address.let { b -> (b[0].toInt() and 0xff) == 100 && (b[1].toInt() and 0xc0) == 64 }
            is Inet6Address -> a.address.let { b ->
                val mapped = (0 until 10).all { b[it].toInt() == 0 } && b[10].toInt() == -1 && b[11].toInt() == -1
                if (mapped) (b[12].toInt() and 0xff) == 100 && (b[13].toInt() and 0xc0) == 64
                else (b[0].toInt() and 0xff) == 0xfd && (b[1].toInt() and 0xff) == 0x7a && (b[2].toInt() and 0xff) == 0x11 &&
                    (b[3].toInt() and 0xff) == 0x5c && (b[4].toInt() and 0xff) == 0xa1 && (b[5].toInt() and 0xff) == 0xe0
            }
            else -> false
        }
    }
}

/**
 * Listens on port 7879 while the app is open, for Macs on the tailnet offering to pair. One JSON line in, one line
 * back naming the phone. Anything not from a Tailscale address, or not an offer, is dropped.
 */
class PairOfferListener(
    private val deviceName: () -> String,
    private val onOffer: (PairOffer) -> Unit,
    private val port: Int = PairOffer.PORT,
    private val allow: (InetAddress) -> Boolean = PairOffer::fromTailnet,
) {
    @Volatile private var server: ServerSocket? = null

    val isListening: Boolean get() = server?.isClosed == false

    fun start() {
        if (isListening) return
        val s = runCatching { ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(port)) } }.getOrNull() ?: return
        server = s
        thread(name = "mindmill-offers", isDaemon = true) {
            while (!s.isClosed) {
                val c = runCatching { s.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { handle(c) }
            }
        }
    }

    fun stop() {
        runCatching { server?.close() }
        server = null
    }

    private fun handle(c: Socket) {
        c.use {
            if (!allow(c.inetAddress)) return
            c.soTimeout = 3_000
            val line = readLine(c) ?: return
            val offer = PairOffer.parse(line, System.currentTimeMillis()) ?: return
            onOffer(offer)
            val out = c.getOutputStream()
            out.write((jsonOf("ok" to true, "device" to deviceName()).toString() + "\n").toByteArray(Charsets.UTF_8))
            out.flush()
        }
    }

    private fun readLine(c: Socket): String? = runCatching {
        val input = c.getInputStream()
        val out = ByteArrayOutputStream()
        while (out.size() < 4096) {
            val b = input.read()
            if (b < 0 || b == '\n'.code) break
            out.write(b)
        }
        out.toString(Charsets.UTF_8.name())
    }.getOrNull()?.takeIf { it.isNotBlank() }
}
