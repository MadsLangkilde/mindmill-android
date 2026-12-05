package dk.langkilde.mindmill.remote

import kotlinx.serialization.json.JsonObject

/** One target of `test.status`: what a Build session can deliver to test, and what stops it when it can't. */
data class TestTarget(
    val id: String,
    val title: String,
    val ready: Boolean,
    /** Why this computer can't deliver it at all (an iPhone build on Windows). */
    val unavailable: String? = null,
    /** The required set-up items that aren't done yet; optional ones (Tailscale for away from home) don't block. */
    val missing: List<String> = emptyList(),
    val type: String? = null,
    /** How it reaches the phone: apk, url or preview. */
    val kind: String? = null,
    /** What the Mac is doing for it now, while a build of it runs. */
    val working: Working? = null,
) {
    /** A build under way: its [step] ("Compiling", "Running the tests") and since when ([since], seconds since 1970). */
    data class Working(val step: String?, val since: Double?) {
        companion object {
            fun parse(o: JsonObject?): Working? = o?.let { Working(it.string("step")?.trim()?.takeIf(String::isNotEmpty), it.double("since")) }
        }
    }

    val buildLabel: String
        get() = when (kind) {
            "apk" -> "Build and send to this phone"
            "url" -> "Start it and open it here"
            else -> "Build a preview"
        }

    val canDeliver: Boolean get() = ready && unavailable == null

    /** Why it can't be delivered now, in one line; null when it can. */
    val whyNot: String?
        get() = when {
            unavailable != null -> unavailable
            ready -> null
            missing.isNotEmpty() -> "Needs: " + missing.joinToString(", ")
            else -> "Not set up yet"
        }

    companion object {
        /** Only what this phone can try itself: Android apps and websites (a Mac that doesn't say: everything). */
        fun forAndroid(type: String?): Boolean = type == null || type == "android" || type == "web"

        fun list(status: JsonObject?): List<TestTarget> = status.objects("targets").mapNotNull { t ->
            val id = t.text("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            TestTarget(
                id = id,
                title = t.string("title") ?: id,
                ready = t.bool("ready") == true,
                unavailable = t.string("unavailable")?.takeIf { it.isNotBlank() },
                missing = t.objects("checklist").filter { it.string("status") != "ok" && it.bool("required") != false }.mapNotNull { it.string("title") },
                type = t.string("type"),
                kind = t.string("kind"),
                working = Working.parse(t.obj("working")),
            )
        }

        /**
         * The targets the Mac builds now, by its `test.status`: those it says it works on, and those with a delivery
         * still building.
         */
        fun building(status: JsonObject?): Set<String> =
            (status.objects("targets").filter { it.obj("working") != null }.mapNotNull { it.text("id") } +
                status.objects("deliveries").filter { it.string("state") == "building" }.mapNotNull { it.string("target") }).toSet()

        /** Whether the Mac's deliveries say how they are (building, ready…): a Mac too old for that can't say a build ended. */
        fun saysStates(status: JsonObject?): Boolean =
            status.objects("deliveries").let { d -> d.isEmpty() || d.any { it.string("state") != null } }
    }
}
