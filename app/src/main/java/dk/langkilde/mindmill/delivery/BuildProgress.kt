package dk.langkilde.mindmill.delivery

/**
 * Where one target's latest build is, for its card on Test: the steps from building on the Mac to installed on this
 * phone, each done, going on, failed or still to come, and the one thing to do next. Everything about that build
 * shows here, in this order, so nothing about it pops up anywhere else.
 */
data class BuildProgress(val steps: List<Step>, val next: Next, val headline: Headline) {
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
    }

    enum class Headline(val words: String) {
        NONE("Not built yet"), BUILDING("Building"), BUILD_FAILED("Build failed"), READY("Ready to install"),
        INSTALLING("Installing"), INSTALLED("Installed"), NOT_INSTALLED("Not installed"), OPEN("Ready to open"),
    }

    companion object {
        /**
         * [latest]: the target's newest build; [step]: how installing it on this phone goes; [asking]: the phone just
         * asked for a build the Mac doesn't list yet; [askFailed]: why asking for one failed before there was a build.
         */
        fun of(kind: String?, mac: String, latest: Delivery?, step: InstallStep?, asking: Boolean, askFailed: String?): BuildProgress {
            val apk = (latest?.kind ?: kind) == "apk"
            val buildTitle = when {
                !apk && (latest?.kind ?: kind) == "url" -> "Start it on $mac"
                else -> "Build on $mac"
            }
            if (asking || latest?.isBuilding == true) {
                val steps = listOf(Step(buildTitle, State.ACTIVE, "This can take a few minutes.")) + if (apk) after(State.TODO, State.TODO) else emptyList()
                return BuildProgress(steps, Next.WAIT, Headline.BUILDING)
            }
            if (latest == null) {
                val steps = askFailed?.let { listOf(Step(buildTitle, State.FAILED, it)) }.orEmpty()
                return BuildProgress(steps, Next.BUILD, if (askFailed != null) Headline.BUILD_FAILED else Headline.NONE)
            }
            if (latest.hasFailed) {
                return BuildProgress(listOf(Step(buildTitle, State.FAILED, latest.message ?: "The build failed.")), Next.BUILD, Headline.BUILD_FAILED)
            }
            val built = Step(buildTitle, State.DONE)
            if (!apk) return BuildProgress(listOf(built), Next.OPEN, Headline.OPEN)
            return when (step) {
                is InstallStep.Downloading -> BuildProgress(
                    listOf(built, Step(SEND, State.ACTIVE, progress = step.of?.takeIf { it > 0 }?.let { (step.bytes.toFloat() / it).coerceIn(0f, 1f) }, bar = true),
                        Step(INSTALL, State.TODO)),
                    Next.WAIT, Headline.INSTALLING,
                )
                InstallStep.Installing -> BuildProgress(
                    listOf(built, Step(SEND, State.DONE), Step(INSTALL, State.ACTIVE, "If Android asks, confirm on the screen that opens.")),
                    Next.WAIT, Headline.INSTALLING,
                )
                InstallStep.Installed -> BuildProgress(listOf(built) + after(State.DONE, State.DONE), Next.BUILD, Headline.INSTALLED)
                is InstallStep.Failed -> BuildProgress(
                    listOf(built, Step(SEND, State.DONE), Step(INSTALL, State.FAILED, step.message)),
                    if (step.uninstall != null) Next.UNINSTALL else Next.INSTALL, Headline.NOT_INSTALLED,
                )
                InstallStep.NeedsPermission -> BuildProgress(
                    listOf(built, Step(SEND, State.TODO), Step(INSTALL, State.FAILED, "Mindmill isn't allowed to install apps on this phone yet.")),
                    Next.ALLOW_INSTALLS, Headline.NOT_INSTALLED,
                )
                null -> when {
                    latest.state == "installed" -> BuildProgress(listOf(built) + after(State.DONE, State.DONE), Next.BUILD, Headline.INSTALLED)
                    latest.state == "sent" && latest.message != null -> BuildProgress(
                        listOf(built, Step(SEND, State.DONE), Step(INSTALL, State.FAILED, latest.message)), Next.INSTALL, Headline.NOT_INSTALLED,
                    )
                    else -> BuildProgress(listOf(built) + after(State.TODO, State.TODO), Next.INSTALL, Headline.READY)
                }
            }
        }

        private const val SEND = "Send it to this phone"
        private const val INSTALL = "Install it"
        private fun after(send: State, install: State) = listOf(Step(SEND, send), Step(INSTALL, install))

        /** The newest build of [target], by when the Mac started it, else the order the list has. */
        fun latest(target: String, deliveries: List<Delivery>): Delivery? =
            deliveries.withIndex().filter { it.value.target == target }
                .minWithOrNull(compareByDescending<IndexedValue<Delivery>> { it.value.created ?: Double.NEGATIVE_INFINITY }.thenBy { it.index })?.value
    }
}
