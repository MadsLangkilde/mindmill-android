package dk.langkilde.mindmill.delivery

import dk.langkilde.mindmill.delivery.BuildProgress.Headline
import dk.langkilde.mindmill.delivery.BuildProgress.Next
import dk.langkilde.mindmill.delivery.BuildProgress.State
import dk.langkilde.mindmill.remote.TestTarget
import dk.langkilde.mindmill.remote.parseJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BuildProgressTest {
    private val built = Delivery(id = "d1", scope = "s", target = "android", kind = "apk", title = "Android app", url = null, size = 10, state = "sent")
    private val now = 1_000_000L
    private fun of(
        latest: Delivery?, step: InstallStep? = null, asking: Boolean = false, askFailed: String? = null, working: TestTarget.Working? = null,
    ) = BuildProgress.of("apk", "Mac", latest, step, asking, askFailed, working, now)
    private fun BuildProgress.states() = steps.map { it.state }

    @Test
    fun aBuildGoesStepByStepFromTheMacToInstalledWithOneThingToDo() {
        val none = of(null)
        assertEquals(Headline.NONE, none.headline)
        assertTrue(none.steps.isEmpty())
        assertEquals(Next.BUILD, none.next)

        val building = of(null, asking = true)
        assertEquals(listOf(State.ACTIVE, State.TODO, State.TODO), building.states())
        assertEquals("Build on Mac", building.steps[0].title)
        assertEquals(Next.WAIT, building.next)

        assertEquals(Headline.READY to Next.INSTALL, of(built).let { it.headline to it.next })
        val downloading = of(built, InstallStep.Downloading(5, 10))
        assertEquals(listOf(State.DONE, State.ACTIVE, State.TODO), downloading.states())
        assertEquals(0.5f, downloading.steps[1].progress!!, 0f)
        assertTrue(downloading.steps[1].bar)
        assertEquals(listOf(State.DONE, State.DONE, State.ACTIVE), of(built, InstallStep.Installing(now)).states())
        val installed = of(built, InstallStep.Installed)
        assertEquals(listOf(State.DONE, State.DONE, State.DONE), installed.states())
        assertEquals(Headline.INSTALLED to Next.BUILD, installed.headline to installed.next)
        assertEquals(Headline.INSTALLED, of(built.copy(state = "installed")).headline)
    }

    @Test
    fun whatWentWrongShowsAtTheStepItWentWrong() {
        val failed = of(built.copy(state = "failed", message = "The build failed. Unresolved reference: x"))
        assertEquals(listOf(State.FAILED), failed.states())
        assertEquals("The build failed. Unresolved reference: x", failed.steps[0].detail)
        assertEquals(Headline.BUILD_FAILED to Next.BUILD, failed.headline to failed.next)

        val offline = of(null, askFailed = "Can't reach the Mac right now.")
        assertEquals(State.FAILED, offline.steps.single().state)
        assertEquals(Headline.BUILD_FAILED, offline.headline)

        val key = of(built, InstallStep.Failed("This phone already has dk.x, signed with another key.", uninstall = "dk.x"))
        assertEquals(listOf(State.DONE, State.DONE, State.FAILED), key.states())
        assertEquals(Next.UNINSTALL, key.next)
        assertEquals(Next.INSTALL, of(built, InstallStep.Failed("Storage")).next)
        assertEquals(Next.ALLOW_INSTALLS, of(built, InstallStep.NeedsPermission).next)

        val toldByTheMac = of(built.copy(message = "The phone already has dk.x, signed with another key."))
        assertEquals(State.FAILED, toldByTheMac.steps.last().state)
        assertEquals(Headline.NOT_INSTALLED to Next.INSTALL, toldByTheMac.headline to toldByTheMac.next)
    }

    @Test
    fun aLinkOrPreviewIsOpenedNotInstalled() {
        val url = built.copy(kind = "url", url = "http://mac:3000/")
        val p = BuildProgress.of("url", "Mac", url, null, false, null)
        assertEquals("Start it on Mac", p.steps.single().title)
        assertEquals(Next.OPEN, p.next)
    }

    @Test
    fun theLatestBuildIsTheNewestOfItsTarget() {
        val old = built.copy(id = "old", created = 100.0)
        val new = built.copy(id = "new", created = 200.0)
        val other = built.copy(id = "web", target = "web", created = 300.0)
        assertEquals("new", BuildProgress.latest("android", listOf(old, other, new))?.id)
        assertEquals("a", BuildProgress.latest("android", listOf(built.copy(id = "a"), built.copy(id = "b")))?.id)
        assertEquals(null, BuildProgress.latest("ios", listOf(old)))
    }

    @Test
    fun aBrokenBuildOffersAFixAndShowsItGoingOnUntilTheFixedVersionComes() {
        val failed = built.copy(state = "failed", message = "The build failed. Foo.kt:3:1: Unresolved reference: bar")
        assertTrue(of(failed).offerFix)
        assertTrue(of(built.copy(message = "The phone has a newer version.")).offerFix)
        assertFalse("uninstalling is the user's own fix", of(built, InstallStep.Failed("Signed with another key.", uninstall = "dk.x")).offerFix)
        assertFalse(of(built).offerFix)

        val working = of(failed.copy(fix = DeliveryFix("s1", "Fix the App build", DeliveryFix.State.WORKING)))
        assertEquals(Headline.FIXING to Next.WAIT, working.headline to working.next)
        assertEquals(listOf(State.FAILED, State.ACTIVE, State.TODO, State.TODO, State.TODO), working.states())
        assertEquals("“Fix the App build” is working on it.", working.steps[1].detail)
        assertFalse(working.offerFix)

        val asks = of(failed.copy(fix = DeliveryFix("s1", null, DeliveryFix.State.NEEDS_YOU)))
        assertEquals(Headline.FIX_WAITS to Next.OPEN_SESSION, asks.headline to asks.next)
        assertEquals(Next.OPEN_SESSION, of(failed.copy(fix = DeliveryFix("s1", null, DeliveryFix.State.STOPPED))).next)

        val install = of(built.copy(message = "Newer version on the phone.", fix = DeliveryFix("s1", null, DeliveryFix.State.WORKING)))
        assertEquals(listOf(State.DONE, State.FAILED, State.ACTIVE, State.TODO, State.TODO, State.TODO), install.states())

        val rebuilding = of(built.copy(id = "d2", state = "building", fixes = "d1", step = "Building the APK…"))
        assertEquals("Build the fixed version on Mac", rebuilding.steps[0].title)
        assertEquals("Building the APK…", rebuilding.steps[0].detail)

        val fixedThenFailed = of(failed.copy(fix = DeliveryFix("s1", null, DeliveryFix.State.FAILED, next = "d9")))
        assertEquals(Headline.BUILD_FAILED, fixedThenFailed.headline)
        assertTrue(fixedThenFailed.offerFix)
    }

    @Test
    fun aFailedAskShowsOnTheCardEvenWithAnOlderBuild() {
        val older = built.copy(id = "old", state = "installed", created = 100.0)
        val problem = BuildProblem.of("Can't reach Mac right now.", older)
        assertTrue(problem.appliesTo(older))
        val card = BuildProgress.onCard(older, problem, working = null)
        assertNull("the older build goes with the earlier ones", card)
        val p = of(card, askFailed = problem.message)
        assertEquals(Headline.BUILD_FAILED, p.headline)
        assertEquals("Can't reach Mac right now.", p.steps.single().detail)
        assertEquals(listOf(Diagnosis.Fix.RETRY), p.fixes)

        val newer = built.copy(id = "new", state = "sent", created = 200.0)
        assertFalse("a newer build takes the card back", problem.appliesTo(newer))
        assertEquals(newer, BuildProgress.onCard(newer, problem.takeIf { it.appliesTo(newer) }, null))
        assertEquals(older, BuildProgress.onCard(older, null, null))
    }

    @Test
    fun aRefusalWhileTheMacBuildsShowsWithThatBuildUntilItEnds() {
        val busy = built.copy(id = "busy", state = "building", created = 100.0)
        val refused = BuildProblem("Android app is already building, since 14:02.", latestThen = "old", atSeconds = 200.0)
        assertTrue(refused.appliesTo(busy))
        assertEquals(busy, BuildProgress.onCard(busy, refused, null))
        val p = of(busy, askFailed = refused.message)
        assertEquals(Headline.BUILDING, p.headline)
        assertEquals("Android app is already building, since 14:02.", p.note)
        assertFalse(refused.appliesTo(busy.copy(state = "sent")))
        assertFalse("a build started after the ask isn't the one it met", refused.appliesTo(busy.copy(created = 300.0)))

        val known = BuildProblem.of("Android app is already building.", busy)
        assertTrue(known.appliesTo(busy))
        assertFalse(known.appliesTo(busy.copy(state = "failed")))
        assertTrue(BuildProblem.of("No connection.", null).appliesTo(null))
    }

    @Test
    fun aFailedBuildSaysWhyAndOffersItsFixesInOrder() {
        val d = Delivery.parse(parseJsonObject(
            """{"id":"d9","target":"android","kind":"apk","title":"Android app","state":"failed","message":"The build failed.",
               "diagnosis":{"title":"Another build is in the way","detail":"A Gradle daemon holds the files.","fixes":["repair","retry","restart","later"]}}""",
        )!!)!!
        val p = of(d)
        assertEquals(Headline.BUILD_FAILED to Next.BUILD, p.headline to p.next)
        assertEquals("Another build is in the way", p.steps.single().detail)
        assertEquals("A Gradle daemon holds the files.", p.diagnosis?.detail)
        assertEquals(listOf(Diagnosis.Fix.REPAIR, Diagnosis.Fix.RETRY, Diagnosis.Fix.RESTART), p.fixes)
        assertEquals(listOf("Fix testing", "Build again", "Restart Mindmill"), p.fixes.map { it.label })

        val plain = of(built.copy(state = "failed", message = "Gradle failed."))
        assertEquals("Gradle failed.", plain.steps.single().detail)
        assertEquals(listOf(Diagnosis.Fix.RETRY), plain.fixes)
        assertNull(Diagnosis.parse(parseJsonObject("""{"detail":"no title"}""")))
        assertEquals(listOf(Diagnosis.Fix.RETRY), of(built.copy(state = "failed", diagnosis = Diagnosis("Odd", null, emptyList()))).fixes)
        assertTrue("nothing to fix while it goes well", of(built).fixes.isEmpty())
    }

    @Test
    fun whileItBuildsItSaysWhatAndForHowLong() {
        val working = TestTarget.Working("Running the tests", since = 875.0)
        val p = of(null, working = working)
        assertTrue(p.isBuilding)
        assertEquals("Running the tests · for 2 min", p.steps[0].detail)
        val building = built.copy(state = "building", created = 975.0)
        assertEquals("for 25 s", of(building).steps[0].detail)
        assertEquals("This can take a few minutes.", of(null, asking = true).steps[0].detail)
        assertEquals("Compiling", of(null, working = TestTarget.Working("Compiling", null)).steps[0].detail)
        assertEquals("45 s", BuildProgress.elapsed(45))
        assertEquals("1 h 5 min", BuildProgress.elapsed(3_900))
        assertEquals("2 h", BuildProgress.elapsed(7_200))
        assertEquals("0 s", BuildProgress.elapsed(-3))
    }

    @Test
    fun anInstallAndroidNeverAnswersOffersTryAgain() {
        val waiting = of(built, InstallStep.Installing(now - 60_000))
        assertEquals(Headline.INSTALLING to Next.WAIT, waiting.headline to waiting.next)
        val stuck = of(built, InstallStep.Installing(now - InstallStep.Installing.PATIENCE_MS))
        assertEquals(Headline.NOT_INSTALLED to Next.INSTALL, stuck.headline to stuck.next)
        assertEquals(State.FAILED, stuck.steps.last().state)
        assertEquals(InstallStep.Installing.STUCK, stuck.steps.last().detail)
        assertTrue(InstallStep.Installing(0).isStuck(2 * 60_000))
        assertFalse(InstallStep.Installing(0).isStuck(60_000))
    }

    @Test
    fun aBuildThePhoneWaitsOnThatTheMacDoesntListStopsStarting() {
        val asked = mapOf("android" to 0L, "web" to 15_000L, "ios" to 0L)
        assertEquals(setOf("android"), BuildsStarting.stale(asked, building = setOf("ios"), macSaysStates = true, nowMillis = 25_000))
        assertTrue(BuildsStarting.stale(asked, emptySet(), macSaysStates = false, nowMillis = 99_000).isEmpty())
        assertTrue("the Mac lists a build some seconds after it was asked", BuildsStarting.stale(mapOf("a" to 0L), emptySet(), true, 5_000).isEmpty())
    }
}
