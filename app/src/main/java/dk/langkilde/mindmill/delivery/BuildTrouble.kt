package dk.langkilde.mindmill.delivery

import dk.langkilde.mindmill.remote.string
import dk.langkilde.mindmill.remote.strings
import kotlinx.serialization.json.JsonObject

/** Why a build failed in plain words, and what to try in the order to offer it: a failed delivery's `diagnosis`. */
data class Diagnosis(val title: String, val detail: String?, val fixes: List<Fix>) {
    enum class Fix(val id: String, val label: String) {
        RETRY("retry", "Build again"),
        REPAIR("repair", "Fix testing"),
        RESTART("restart", "Restart Mindmill");

        companion object {
            fun of(id: String?): Fix? = entries.firstOrNull { it.id == id }
        }
    }

    companion object {
        /** Null when the Mac sent none; fixes this phone doesn't know are left out. */
        fun parse(o: JsonObject?): Diagnosis? {
            val title = o.string("title")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return Diagnosis(title, o.string("detail")?.trim()?.takeIf { it.isNotEmpty() }, o.strings("fixes").mapNotNull(Fix::of).distinct())
        }
    }
}

/**
 * Asking the Mac for a build failed before it made one (it was refused, or the Mac didn't answer) at [atSeconds].
 * [latestThen] is the target's newest build the phone knew then, and whether it was building: the failure stands on
 * the target's card until a newer build turns up or the one that was building ends. A build the phone didn't know
 * yet that had started before the ask (the one the Mac was busy with) keeps it too, while it builds.
 */
data class BuildProblem(
    val message: String,
    val latestThen: String? = null,
    val latestWasBuilding: Boolean = false,
    val atSeconds: Double = System.currentTimeMillis() / 1000.0,
) {
    fun appliesTo(latest: Delivery?): Boolean = when {
        latest == null -> latestThen == null
        latest.id == latestThen -> !(latestWasBuilding && !latest.isBuilding)
        else -> latest.isBuilding && (latest.created ?: Double.MAX_VALUE) <= atSeconds
    }

    companion object {
        fun of(message: String, latest: Delivery?) = BuildProblem(message, latest?.id, latest?.isBuilding == true)
    }
}

/** Targets the phone asked to build, checked against what the Mac's `test.status` says builds now. */
object BuildsStarting {
    /** The Mac lists a build some seconds after it was asked for: until then the phone's own word stands. */
    const val GRACE_MS = 20_000L

    /**
     * The targets the phone still waits on although the Mac says nothing builds them: [asked] is when each was asked
     * for, [building] the targets the Mac builds now. [macSaysStates]: its deliveries say whether they are building
     * (a Mac too old to say is left alone).
     */
    fun stale(asked: Map<String, Long>, building: Set<String>, macSaysStates: Boolean, nowMillis: Long): Set<String> =
        if (!macSaysStates) emptySet() else asked.filter { (target, at) -> target !in building && nowMillis - at >= GRACE_MS }.keys
}
