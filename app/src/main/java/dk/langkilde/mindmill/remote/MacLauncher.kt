package dk.langkilde.mindmill.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest

/** What asking the Mac's launcher to start Mindmill came to. */
enum class LaunchResult {
    /** Mindmill is starting on the Mac, in the background. */
    STARTED,

    /** Mindmill was running already. */
    RUNNING,

    /** The launcher said no: it doesn't know this phone any more, or it is turned off on the Mac. */
    REFUSED,

    /** Nothing answered on the launcher port: it is off, the Mac sleeps, or it can't be reached from here. */
    NO_ANSWER;

    val ok: Boolean get() = this == STARTED || this == RUNNING
}

/** What to say in the layout when asking [mac]'s launcher didn't start Mindmill, or that it did. */
fun LaunchResult.message(mac: String): String = when (this) {
    LaunchResult.STARTED -> "Starting Mindmill on $mac."
    LaunchResult.RUNNING -> "Mindmill is running on $mac already."
    LaunchResult.REFUSED -> "$mac said no: starting Mindmill from the phone is turned off there " +
        "(Settings → General → In the Background), or it doesn't know this phone any more."
    LaunchResult.NO_ANSWER -> "Nothing answered on $mac: starting Mindmill from the phone is off, $mac is asleep, " +
        "or it can't be reached from here."
}

/** What asking the Mac's launcher to restart Mindmill came to. */
enum class RestartResult {
    /** The running Mindmill was stopped and started again. */
    RESTARTED,

    /** Mindmill wasn't running, so the launcher started it. */
    STARTED,

    /** The launcher only knows how to start Mindmill (version 1): it has to be restarted on the Mac. */
    OLD_LAUNCHER,

    /** The launcher said no: it doesn't know this phone any more, or it is turned off on the Mac. */
    REFUSED,

    /** Nothing answered on the launcher port. */
    NO_ANSWER;

    val ok: Boolean get() = this == RESTARTED || this == STARTED
}

/** What to say in the layout about asking [mac]'s launcher to restart Mindmill. */
fun RestartResult.message(mac: String): String = when (this) {
    RestartResult.RESTARTED -> "Restarting Mindmill on $mac."
    RestartResult.STARTED -> "Mindmill wasn't running on $mac, so it was started."
    RestartResult.OLD_LAUNCHER -> "$mac can only start Mindmill from the phone, not restart it: update Mindmill there. " +
        "Until then, quit Mindmill on $mac and open it again."
    RestartResult.REFUSED -> "$mac said no: starting Mindmill from the phone is turned off there " +
        "(Settings → General → In the Background), or it doesn't know this phone any more. Restart Mindmill on $mac."
    RestartResult.NO_ANSWER -> "Nothing answered on $mac: starting Mindmill from the phone is off, $mac is asleep, " +
        "or it can't be reached from here. Restart Mindmill on $mac."
}

/** The proof the launcher wants: the token itself never goes over the plain connection. */
object LauncherProof {
    fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    fun tokenHash(token: String): String = sha256Hex(token)

    fun proof(token: String, nonce: String): String = sha256Hex(tokenHash(token) + nonce)
}

/**
 * Asks the small launcher on a paired Mac to start or restart Mindmill (docs/remote-api.md, "Starting Mindmill from
 * the phone"): plain TCP to the Mac's hosts in order, one line each way. The first `OK` wins; a host that doesn't
 * answer, or answers something else, hands over to the next. A restart waits up to [restartTimeoutMs] for its answer:
 * the launcher stops Mindmill first, forcing it after 10 seconds.
 */
class MacLauncher(
    private val connectTimeoutMs: Int = 3_000,
    private val readTimeoutMs: Int = 10_000,
    private val restartTimeoutMs: Int = 30_000,
) {
    suspend fun start(hosts: List<String>, port: Int, token: String): LaunchResult = withContext(Dispatchers.IO) {
        var refused = false
        for (host in hosts) {
            when (val r = ask(host, port, token)) {
                LaunchResult.STARTED, LaunchResult.RUNNING -> return@withContext r
                LaunchResult.REFUSED -> refused = true
                else -> Unit
            }
        }
        if (refused) LaunchResult.REFUSED else LaunchResult.NO_ANSWER
    }

    /**
     * Restarts Mindmill on the Mac with `RESTART`, which only a version 2 launcher takes: an older one isn't asked
     * anything ([RestartResult.OLD_LAUNCHER]).
     */
    suspend fun restart(hosts: List<String>, port: Int, token: String): RestartResult = withContext(Dispatchers.IO) {
        var refused = false
        for (host in hosts) {
            var greeting: Greeting? = null
            val answer = exchange(host, port, token, "RESTART", minVersion = 2, readAnswerMs = restartTimeoutMs) { greeting = it }
            when {
                answer == "OK restarted" -> return@withContext RestartResult.RESTARTED
                answer == "OK" || answer?.startsWith("OK ") == true -> return@withContext RestartResult.STARTED
                answer == "NO" || answer?.startsWith("NO ") == true -> refused = true
                (greeting?.version ?: 2) < 2 -> return@withContext RestartResult.OLD_LAUNCHER
            }
        }
        if (refused) RestartResult.REFUSED else RestartResult.NO_ANSWER
    }

    /**
     * Whether the launcher greets on any of [hosts]: the Mac is awake and reachable, so when Mindmill doesn't answer,
     * it is closed there. Nothing is sent; the launcher drops the connection by itself.
     */
    suspend fun awake(hosts: List<String>, port: Int): Boolean = withContext(Dispatchers.IO) {
        hosts.any { host ->
            runCatching {
                val address = InetSocketAddress(host, port)
                !address.isUnresolved && Socket().use { s ->
                    s.connect(address, connectTimeoutMs)
                    s.soTimeout = readTimeoutMs
                    parseGreetingLine(readLine(s.getInputStream())) != null
                }
            }.getOrDefault(false)
        }
    }

    /** One host; null when nothing that speaks the launcher's protocol answered there. */
    fun ask(host: String, port: Int, token: String): LaunchResult? =
        parseAnswer(exchange(host, port, token, "START", minVersion = 1, readAnswerMs = readTimeoutMs))

    /**
     * Greets [host] and, when its launcher is at least [minVersion], sends `<verb> <proof>` and reads the answer line.
     * Null when nothing answered or the launcher is too old; [greeted] hears the greeting either way.
     */
    private fun exchange(
        host: String, port: Int, token: String, verb: String, minVersion: Int, readAnswerMs: Int, greeted: (Greeting) -> Unit = {},
    ): String? = try {
        val address = InetSocketAddress(host, port)
        if (address.isUnresolved) {
            null
        } else {
            Socket().use { s ->
                s.connect(address, connectTimeoutMs)
                s.soTimeout = readTimeoutMs
                val greeting = parseGreetingLine(readLine(s.getInputStream()))
                greeting?.let(greeted)
                if (greeting == null || greeting.version < minVersion) {
                    null
                } else {
                    s.getOutputStream().apply {
                        write("$verb ${LauncherProof.proof(token, greeting.nonce)}\n".toByteArray(Charsets.UTF_8))
                        flush()
                    }
                    s.soTimeout = readAnswerMs
                    readLine(s.getInputStream())?.trim()
                }
            }
        }
    } catch (_: Exception) {
        null
    }

    /** The launcher's first line: its protocol [version] (1 starts Mindmill; 2 also restarts it) and a fresh [nonce]. */
    data class Greeting(val version: Int, val nonce: String)

    companion object {
        private val GREETING = Regex("MINDMILL ([1-9][0-9]{0,2}) ([0-9a-fA-F]{32})")

        fun parseGreetingLine(line: String?): Greeting? =
            line?.trim()?.let { GREETING.matchEntire(it) }?.let { Greeting(it.groupValues[1].toInt(), it.groupValues[2]) }

        /** The nonce from the Mac's first line, or null when the line isn't the launcher's. */
        fun parseGreeting(line: String?): String? = parseGreetingLine(line)?.nonce

        fun parseAnswer(line: String?): LaunchResult? {
            val l = line?.trim() ?: return null
            return when {
                l == "OK running" -> LaunchResult.RUNNING
                l == "OK" || l.startsWith("OK ") -> LaunchResult.STARTED
                l == "NO" || l.startsWith("NO ") -> LaunchResult.REFUSED
                else -> null
            }
        }

        /** One line up to `\n`, at most [max] bytes; null when the other side closed first or sent too much. */
        fun readLine(input: InputStream, max: Int = 512): String? {
            val buf = ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b < 0) return null
                if (b == '\n'.code) break
                if (buf.size() >= max) return null
                buf.write(b)
            }
            return buf.toString(Charsets.UTF_8.name()).trimEnd('\r')
        }
    }
}
