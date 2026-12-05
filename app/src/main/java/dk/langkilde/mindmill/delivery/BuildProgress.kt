package dk.langkilde.mindmill.delivery

import dk.langkilde.mindmill.remote.TestTarget

/**
 * Where one target's latest build is, for its card on Test: the steps from building on the Mac to installed on this
 * phone, each done, going on, failed or still to come, and the one thing to do next. Everything about that build
 * shows here, in this order, so nothing about it pops up anywhere else. A failed build says why ([diagnosis]) and
 * offers its [fixes]; [offerFix]: a session can be asked to fix it (`test.fix`); [note] is why asking for another
 * build failed while one is still under way.
 */
data class BuildProgress(
    val steps: List<Step>,
    val next: Next,
    val headline: Headline,
    val fixes: List<Diagnosis.Fix> = emptyList(),
    val diagnosis: Diagnosis? = null,
    val note: String? = null,
    val offerFix: Boolean = false,
) {
    enum class State { TODO, ACTIVE, DONE, FAILED }

    /** [bar]: a progress bar, filled to [progress] when the size is known. */
    data class Step(val title: String, val state: State, val detail: String? = null, val progress: Float? = null, val bar: Boolean = false)

    enum class Next {
        /** Build it (again). */
        BUILD,
        /** Nothing to tap: the Mac builds, or the phone downloads or installs. */
        WAIT,
        INSTALL,
        /** The copy already on the phone has to go first. */
        UNINSTALL,
        /** Mindmill may not install apps yet. */
        ALLOW_INSTALLS,
        /** A link or preview to open. */
        OPEN,
        /** The session fixing it waits for the user, or stopped: go to it. */
        OPEN_SESSION,
    }

    enum class Headline(val words: String) {
        NONE("Not built yet"), BUILDING("Building"), BUILD_FAILED("Build failed"), READY("Ready to install"),
        INSTALLING("Installing"), INSTALLED("Installed"), NOT_INSTALLED("Not installed"), OPEN("Ready to open"),
        FIXING("Being fixed"), FIX_WAITS("The fix needs you"),
    }

    val isBuilding: Boolean get() = headline == Headline.BUILDING

    companion object {
        /**
         * [latest]: the build the card shows (see [onCard]); [step]: how installing it on this phone goes; [asking]: the
         * phone just asked for a build the Mac doesn't list yet; [askFailed]: why asking for one failed; [working]: what
         * the Mac says it is doing for the target now. [nowMillis] times a build under way and an install that hangs.
         */
        fun of(
            kind: String?, mac: String, latest: Delivery?, step: InstallStep?, asking: Boolean, askFailed: String?,
            working: TestTarget.Working? = null, nowMillis: Long = System.currentTimeMillis(),
        ): BuildProgress {
            val apk = (latest?.kind ?: kind) == "apk"
            val buildTitle = when {
                !apk && (latest?.kind ?: kind) == "url" -> "Start it on $mac"
                else -> "Build on $mac"
            }
            if (asking || working != null || latest?.isBuilding == true) {
                val building = latest?.takeIf { it.isBuilding }
                val title = if (building?.fixes != null) "Build the fixed version on $mac" else buildTitle
                val since = working?.since ?: building?.created
                val detail = listOfNotNull(
                    working?.step ?: building?.step,
                    since?.let { "for " + elapsed(((nowMillis / 1000.0) - it).toLong()) },
                ).joinToString(" · ").ifEmpty { "This can take a few minutes." }
                val steps = listOf(Step(title, State.ACTIVE, detail)) + if (apk) after(State.TODO, State.TODO) else emptyList()
                return BuildProgress(steps, Next.WAIT, Headline.BUILDING, note = askFailed)
            }
            if (askFailed != null) {
                return BuildProgress(listOf(Step(buildTitle, State.FAILED, askFailed)), Next.BUILD, Headline.BUILD_FAILED, listOf(Diagnosis.Fix.RETRY))
            }
            if (latest == null) return BuildProgress(emptyList(), Next.BUILD, Headline.NONE)
            latest.fix?.takeIf { it.pending || it.state == DeliveryFix.State.BUILDING }?.let { fix -> return fixing(latest, fix, buildTitle, mac, apk) }
            if (latest.hasFailed) {
                val d = latest.diagnosis
                return BuildProgress(
                    listOf(Step(buildTitle, State.FAILED, d?.title ?: latest.message ?: "The build failed.")), Next.BUILD, Headline.BUILD_FAILED,
                    d?.fixes?.takeIf { it.isNotEmpty() } ?: listOf(Diagnosis.Fix.RETRY), d, offerFix = true,
                )
            }
            val built = Step(buildTitle, State.DONE)
            if (!apk) return BuildProgress(listOf(built), Next.OPEN, Headline.OPEN)
            return when (step) {
                is InstallStep.Downloading -> BuildProgress(
                    listOf(built, Step(SEND, State.ACTIVE, progress = step.of?.takeIf { it > 0 }?.let { (step.bytes.toFloat() / it).coerceIn(0f, 1f) }, bar = true),
                        Step(INSTALL, State.TODO)),
                    Next.WAIT, Headline.INSTALLING,
                )
                is InstallStep.Installing -> if (step.isStuck(nowMillis)) BuildProgress(
                    listOf(built, Step(SEND, State.DONE), Step(INSTALL, State.FAILED, InstallStep.Installing.STUCK)),
                    Next.INSTALL, Headline.NOT_INSTALLED,
                ) else BuildProgress(
                    listOf(built, Step(SEND, State.DONE), Step(INSTALL, State.ACTIVE, "If Android asks, confirm on the screen that opens.")),
                    Next.WAIT, Headline.INSTALLING,
                )
                InstallStep.Installed -> BuildProgress(listOf(built) + after(State.DONE, State.DONE), Next.BUILD, Headline.INSTALLED)
                is InstallStep.Failed -> BuildProgress(
                    listOf(built, Step(SEND, State.DONE), Step(INSTALL, State.FAILED, step.message)),
                    if (step.uninstall != null) Next.UNINSTALL else Next.INSTALL, Headline.NOT_INSTALLED, offerFix = step.uninstall == null,
                )
                InstallStep.NeedsPermission -> BuildProgress(
                    listOf(built, Step(SEND, State.TODO), Step(INSTALL, State.FAILED, "Mindmill isn't allowed to install apps on this phone yet.")),
                    Next.ALLOW_INSTALLS, Headline.NOT_INSTALLED,
                )
                null -> when {
                    latest.state == "installed" -> BuildProgress(listOf(built) + after(State.DONE, State.DONE), Next.BUILD, Headline.INSTALLED)
                    latest.state == "sent" && latest.message != null -> BuildProgress(
                        listOf(built, Step(SEND, State.DONE), Step(INSTALL, State.FAILED, latest.message)), Next.INSTALL, Headline.NOT_INSTALLED,
                        offerFix = true,
                    )
                    else -> BuildProgress(listOf(built) + after(State.TODO, State.TODO), Next.INSTALL, Headline.READY)
                }
            }
        }

        /** A session works on what went wrong with [latest]; then the Mac builds the fixed version and sends it. */
        private fun fixing(latest: Delivery, fix: DeliveryFix, buildTitle: String, mac: String, apk: Boolean): BuildProgress {
            val broken = if (latest.hasFailed) listOf(Step(buildTitle, State.FAILED, latest.diagnosis?.title ?: latest.message ?: "The build failed."))
            else listOf(Step(buildTitle, State.DONE), Step(INSTALL, State.FAILED, latest.message ?: "It didn't install."))
            val who = fix.title?.let { "“$it”" } ?: "A session"
            val (fixStep, next, headline) = when (fix.state) {
                DeliveryFix.State.NEEDS_YOU -> Triple(Step("Fix it on $mac", State.FAILED, "$who asks you something first. Answer it; the build follows."),
                    Next.OPEN_SESSION, Headline.FIX_WAITS)
                DeliveryFix.State.STOPPED -> Triple(Step("Fix it on $mac", State.FAILED, "$who stopped before it finished. Tell it to go on, and the build follows."),
                    Next.OPEN_SESSION, Headline.FIX_WAITS)
                DeliveryFix.State.BUILDING -> Triple(Step("Fix it on $mac", State.DONE, "$who fixed it."), Next.WAIT, Headline.FIXING)
                else -> Triple(Step("Fix it on $mac", State.ACTIVE, "$who is working on it."), Next.WAIT, Headline.FIXING)
            }
            val rebuild = Step("Build the fixed version", if (fix.state == DeliveryFix.State.BUILDING) State.ACTIVE else State.TODO)
            return BuildProgress(broken + listOf(fixStep, rebuild) + if (apk) after(State.TODO, State.TODO) else emptyList(), next, headline)
        }

        private const val SEND = "Send it to this phone"
        private const val INSTALL = "Install it"
        private fun after(send: State, install: State) = listOf(Step(SEND, send), Step(INSTALL, install))

        /**
         * The build a target's card shows: its [latest] one, unless asking for a newer one failed ([problem]) and nothing
         * builds now. Then the card shows that failure, and the older build goes with the earlier ones.
         */
        fun onCard(latest: Delivery?, problem: BuildProblem?, working: TestTarget.Working?): Delivery? =
            if (problem != null && problem.appliesTo(latest) && working == null && latest?.isBuilding != true) null else latest

        /** "45 s", "3 min", "1 h 5 min": how long a build has run. */
        fun elapsed(seconds: Long): String {
            val s = seconds.coerceAtLeast(0)
            return when {
                s < 60 -> "$s s"
                s < 3_600 -> "${s / 60} min"
                else -> "${s / 3_600} h" + (s % 3_600 / 60).let { if (it > 0) " $it min" else "" }
            }
        }

        /** The newest build of [target], by when the Mac started it, else the order the list has. */
        fun latest(target: String, deliveries: List<Delivery>): Delivery? =
            deliveries.withIndex().filter { it.value.target == target }
                .minWithOrNull(compareByDescending<IndexedValue<Delivery>> { it.value.created ?: Double.NEGATIVE_INFINITY }.thenBy { it.index })?.value
    }
}
