package dk.langkilde.mindmill.delivery

import dk.langkilde.mindmill.delivery.BuildProgress.Headline
import dk.langkilde.mindmill.delivery.BuildProgress.Next
import dk.langkilde.mindmill.delivery.BuildProgress.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BuildProgressTest {
    private val built = Delivery(id = "d1", scope = "s", target = "android", kind = "apk", title = "Android app", url = null, size = 10, state = "sent")
    private fun of(latest: Delivery?, step: InstallStep? = null, asking: Boolean = false, askFailed: String? = null) =
        BuildProgress.of("apk", "Mac", latest, step, asking, askFailed)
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
        assertEquals(listOf(State.DONE, State.DONE, State.ACTIVE), of(built, InstallStep.Installing).states())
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
}
