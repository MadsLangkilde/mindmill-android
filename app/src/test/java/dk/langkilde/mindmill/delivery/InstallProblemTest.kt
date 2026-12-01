package dk.langkilde.mindmill.delivery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallProblemTest {
    private val signatures = "INSTALL_FAILED_UPDATE_INCOMPATIBLE: Existing package dk.example.game signatures do not match newer version; ignoring!"

    @Test
    fun anAppSignedWithAnotherKeyIsNamedSoItCanBeUninstalled() {
        assertEquals("dk.example.game", InstallProblem.blocking(5, signatures, null))
        assertEquals("dk.example.game", InstallProblem.blocking(null, signatures, "other.pkg"))
        assertEquals("dk.other", InstallProblem.blocking(5, "Conflict", "dk.other"))
        val text = InstallProblem.explain(5, signatures, null)
        assertTrue(text.startsWith("This phone already has dk.example.game, signed with another key"))
        assertTrue(text.endsWith("its data on this phone goes with it."))
    }

    @Test
    fun aNewerVersionOnThePhoneAlsoHasToGoFirst() {
        val said = "INSTALL_FAILED_VERSION_DOWNGRADE: Downgrade detected: Update version code 5 is older than current 7"
        assertEquals("This phone has a newer version of dk.example.game than this build. Uninstall that copy first: its data on this phone goes with it.",
            InstallProblem.explain(4, said, "dk.example.game"))
        assertEquals("dk.example.game", InstallProblem.blocking(4, said, "dk.example.game"))
    }

    @Test
    fun otherFailuresSayWhatAndroidSaidWithNothingToUninstall() {
        assertNull(InstallProblem.blocking(1, "INSTALL_FAILED_INSUFFICIENT_STORAGE", "dk.example.game"))
        assertEquals("INSTALL_FAILED_INSUFFICIENT_STORAGE", InstallProblem.explain(1, "INSTALL_FAILED_INSUFFICIENT_STORAGE", "dk.example.game"))
        assertEquals("The install was cancelled or failed.", InstallProblem.explain(3, null, null))
    }
}
