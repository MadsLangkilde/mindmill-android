package dk.langkilde.mindmill.remote

import dk.langkilde.mindmill.store.StoredPairing
import kotlinx.serialization.json.JsonObject
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException

/**
 * Why the phone can't talk to the Mac, in words the user can act on. [Kind.NOT_ANSWERING]: Mindmill took the
 * connection but didn't answer it, as when it hangs.
 */
data class ConnectionProblem(val kind: Kind, val detail: String? = null) {
    enum class Kind { NO_NETWORK, REFUSED, TIMEOUT, NOT_FOUND, CERTIFICATE, DROPPED, NOT_ANSWERING, OTHER }

    fun message(mac: String): String = when (kind) {
        Kind.NO_NETWORK -> "This phone is offline."
        Kind.REFUSED -> "$mac answered, but Mindmill isn't listening there."
        Kind.NOT_ANSWERING -> "Mindmill on $mac doesn't answer."
        Kind.TIMEOUT -> "$mac didn't answer."
        Kind.NOT_FOUND -> "Can't find $mac on this network."
        Kind.CERTIFICATE -> "This isn't the Mac you paired with: its certificate changed."
        Kind.DROPPED -> "The connection to $mac dropped."
        Kind.OTHER -> detail?.takeIf { it.isNotBlank() }?.let { "Couldn't connect to $mac: $it" } ?: "Couldn't connect to $mac."
    }

    fun tips(mac: String): List<String> {
        val network = "Put the phone on the same Wi-Fi as $mac, or turn on Tailscale on both."
        val running = "Check that Mindmill is open on $mac."
        val remote = "On $mac, turn on Mindmill → Settings → Remote."
        return when (kind) {
            Kind.NO_NETWORK -> listOf("Turn on Wi-Fi or mobile data.", "Away from home, connect to Tailscale on the phone and on $mac.")
            Kind.REFUSED -> listOf(running, remote)
            Kind.CERTIFICATE -> listOf("If Mindmill was reinstalled on $mac, remove it here (More → Connection) and pair again.")
            Kind.NOT_ANSWERING -> listOf("Mindmill may be stuck on $mac: restart it, from here or by quitting it on $mac and opening it again.")
            else -> listOf(network, running, remote)
        }
    }

    /** No point retrying fast: the user has to change something first. */
    val needsUser get() = kind == Kind.CERTIFICATE

    companion object {
        fun from(t: Throwable?): ConnectionProblem {
            var c: Throwable? = t
            while (c != null) {
                if (c is CertificateException) return ConnectionProblem(Kind.CERTIFICATE)
                c = c.cause
            }
            return when (t) {
                null -> ConnectionProblem(Kind.TIMEOUT)
                is ConnectException -> ConnectionProblem(Kind.REFUSED)
                is SocketTimeoutException -> ConnectionProblem(Kind.TIMEOUT)
                is NoRouteToHostException -> ConnectionProblem(Kind.TIMEOUT)
                is UnknownHostException -> ConnectionProblem(Kind.NOT_FOUND)
                is SSLException -> ConnectionProblem(Kind.OTHER, "the secure connection failed")
                is java.io.EOFException -> ConnectionProblem(Kind.DROPPED)
                else -> ConnectionProblem(Kind.OTHER, t.message)
            }
        }

        /** Of the problems seen trying every host, the one that says most about what to do. */
        fun mostTelling(problems: List<ConnectionProblem>): ConnectionProblem? {
            val order = listOf(Kind.CERTIFICATE, Kind.NOT_ANSWERING, Kind.REFUSED, Kind.OTHER, Kind.DROPPED, Kind.TIMEOUT, Kind.NOT_FOUND, Kind.NO_NETWORK)
            return problems.minByOrNull { order.indexOf(it.kind) }
        }
    }
}

sealed interface ConnectionState {
    data object NotPaired : ConnectionState

    /** Trying now. [attempt] 0 is the first try since the app started, the network changed or it connected. */
    data class Connecting(val macName: String, val host: String?, val attempt: Int, val wasConnected: Boolean) : ConnectionState

    data class Connected(val macName: String, val host: String, val hello: HelloInfo) : ConnectionState

    /** A try failed; the next is at [retryAtMillis]. */
    data class Reconnecting(
        val macName: String, val problem: ConnectionProblem, val attempt: Int, val retryAtMillis: Long, val wasConnected: Boolean,
    ) : ConnectionState

    /** Several tries failed: say why and how to fix it. Still retries at [retryAtMillis]. */
    data class Unreachable(val macName: String, val problem: ConnectionProblem, val attempt: Int, val retryAtMillis: Long) : ConnectionState

    /**
     * The Mac is there but Mindmill isn't running on it (closed, or Remote off): not an error. [canStart] when the Mac's
     * launcher can open it from the phone; [declined] once the user said not now. [notAnswering]: its launcher greets
     * (or said Mindmill runs) but Mindmill didn't take the connection, so it may be stuck rather than closed. The phone
     * keeps checking quietly.
     */
    data class MacClosed(val macName: String, val canStart: Boolean, val declined: Boolean, val notAnswering: Boolean = false) : ConnectionState

    data class Unauthorized(val message: String) : ConnectionState
}

/**
 * Whether a failed try means Mindmill is closed on a Mac that is there: it refused the connection (nothing listens
 * on the port), or its launcher greeted. Not when the phone is offline or the certificate is wrong.
 */
fun mindmillClosed(problem: ConnectionProblem, launcherGreets: Boolean): Boolean =
    problem.kind != ConnectionProblem.Kind.NO_NETWORK && problem.kind != ConnectionProblem.Kind.NOT_ANSWERING && !problem.needsUser &&
        (problem.kind == ConnectionProblem.Kind.REFUSED || launcherGreets)

/**
 * Whether to offer restarting Mindmill on [mac] where the phone can't use it: the Mac said it has a launcher, and
 * Mindmill takes the connection without answering, or the launcher answers while Mindmill doesn't.
 */
fun canRestartMindmill(mac: StoredPairing?, state: ConnectionState): Boolean {
    if (mac?.launcherPort == null) return false
    return when (state) {
        is ConnectionState.MacClosed -> state.notAnswering
        is ConnectionState.Unreachable -> state.problem.kind == ConnectionProblem.Kind.NOT_ANSWERING
        is ConnectionState.Reconnecting -> state.problem.kind == ConnectionProblem.Kind.NOT_ANSWERING
        else -> false
    }
}

/** What `app.restart` came to. */
sealed interface AppRestartAnswer {
    /** Mindmill restarts once its answer is out. */
    data object Restarting : AppRestartAnswer

    /** Mindmill didn't, because of [reason] (an entry being edited): "Restart anyway" sends `force`. */
    data class Unsaved(val reason: String) : AppRestartAnswer

    /** Not connected, or no answer in time: Mindmill may hang. */
    data object NoAnswer : AppRestartAnswer

    /** The Mac's Mindmill is older than `app.restart`. */
    data object TooOld : AppRestartAnswer

    data class Failed(val message: String) : AppRestartAnswer

    companion object {
        fun parse(o: JsonObject): AppRestartAnswer =
            if (o.bool("restarting") == true) Restarting
            else Unsaved(o.string("reason")?.trim()?.takeIf { it.isNotEmpty() } ?: "Mindmill on the Mac has changes that aren't saved.")

        /** [wasOpen]: the connection was up when it was asked, so a closed one means Mindmill already went to restart. */
        fun from(e: RemoteException, wasOpen: Boolean): AppRestartAnswer = when {
            e.code == ErrorCodes.OFFLINE && wasOpen -> Restarting
            e.isOffline -> NoAnswer
            e.isUnknownMethod -> TooOld
            else -> Failed(e.userMessage())
        }
    }
}

/** The next step of restarting Mindmill from the phone. */
sealed interface RestartStep {
    /** It restarts: say so and reconnect. */
    data object Reconnect : RestartStep

    /** Show [reason] and offer "Restart anyway". */
    data class AskForce(val reason: String) : RestartStep

    /** Ask the Mac's launcher with `RESTART`. */
    data object UseLauncher : RestartStep

    /** The phone can't restart it: say [message] in the layout. */
    data class Explain(val message: String) : RestartStep
}

/**
 * Restarting Mindmill on a Mac (docs/remote-api.md, "Restarting Mindmill from the phone"): `app.restart` while it
 * answers, else the launcher's `RESTART` when the Mac has one, else the user restarts it on the Mac.
 */
object RestartFlow {
    fun afterApp(answer: AppRestartAnswer, hasLauncher: Boolean, mac: String): RestartStep = when (answer) {
        AppRestartAnswer.Restarting -> RestartStep.Reconnect
        is AppRestartAnswer.Unsaved -> RestartStep.AskForce(answer.reason)
        else -> if (hasLauncher) RestartStep.UseLauncher else RestartStep.Explain(
            when (answer) {
                AppRestartAnswer.TooOld -> "Mindmill on $mac needs updating before the phone can restart it. Quit it on $mac and open it again."
                is AppRestartAnswer.Failed -> "${answer.message} Quit Mindmill on $mac and open it again."
                else -> "Mindmill on $mac doesn't answer, and the phone may not start it there. Quit Mindmill on $mac and open it again. " +
                    "To restart it from the phone next time, allow it on $mac: Settings → General → In the Background."
            },
        )
    }

    fun afterLauncher(result: RestartResult, mac: String): RestartStep =
        if (result.ok) RestartStep.Reconnect else RestartStep.Explain(result.message(mac))

    /** What to say when Mindmill isn't back a minute after it was restarted; [neverLeft]: the old connection never closed. */
    fun gaveUp(mac: String, neverLeft: Boolean): String =
        if (neverLeft) "Mindmill on $mac didn't restart. Try again, or quit it on $mac and open it again."
        else "Mindmill on $mac didn't come back within a minute. Start it from here, or open it on $mac."
}

val ConnectionState.isConnected get() = this is ConnectionState.Connected

val ConnectionState.macName: String?
    get() = when (this) {
        is ConnectionState.Connecting -> macName
        is ConnectionState.Connected -> macName
        is ConnectionState.Reconnecting -> macName
        is ConnectionState.Unreachable -> macName
        is ConnectionState.MacClosed -> macName
        else -> null
    }

class Backoff(private val steps: LongArray = longArrayOf(1_000, 2_000, 4_000, 8_000, 15_000, 30_000)) {
    /** The wait after the [failures]th failure in a row (1 is the first). */
    fun delayMs(failures: Int): Long = steps[(failures - 1).coerceIn(0, steps.lastIndex)]
    val longest get() = steps.last()
}

/**
 * What the connection shows and how long it waits, from what happened. No I/O, so it can be tested: the connection
 * loop reports each try and acts on the delay it gets back.
 */
class ConnectionMachine(
    val macName: String,
    private val backoff: Backoff = Backoff(),
    private val unreachableAfter: Int = 4,
) {
    var failures = 0
        private set
    var everConnected = false
        private set

    fun trying(host: String?): ConnectionState = ConnectionState.Connecting(macName, host, failures, everConnected)

    fun connected(host: String, hello: HelloInfo): ConnectionState {
        failures = 0
        everConnected = true
        return ConnectionState.Connected(macName, host, hello)
    }

    /** A try failed or the socket dropped: the state to show and how long to wait before the next try. */
    fun failed(problem: ConnectionProblem, now: Long): Pair<ConnectionState, Long> {
        failures++
        val delay = if (problem.needsUser) backoff.longest else backoff.delayMs(failures)
        val at = now + delay
        val telling = failures >= unreachableAfter || problem.kind == ConnectionProblem.Kind.NO_NETWORK || problem.needsUser
        val state = if (telling) {
            ConnectionState.Unreachable(macName, problem, failures, at)
        } else {
            ConnectionState.Reconnecting(macName, problem, failures, at, everConnected)
        }
        return state to delay
    }

    /** The network changed or the app came back: start the backoff over. */
    fun reset() {
        failures = 0
    }
}
