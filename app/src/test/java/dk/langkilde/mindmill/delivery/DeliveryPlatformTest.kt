package dk.langkilde.mindmill.delivery

import dk.langkilde.mindmill.remote.jsonOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeliveryPlatformTest {
    @Test fun androidBuildsAndSharedLinksAreKept() {
        assertEquals("apk", Delivery.parse(jsonOf("id" to "d1", "kind" to "apk", "platform" to "android"))?.kind)
        assertEquals("preview", Delivery.parse(jsonOf("id" to "d2", "kind" to "preview"))?.kind)
        assertEquals("url", Delivery.parse(jsonOf("id" to "d3", "kind" to "url", "url" to "https://x"))?.kind)
    }

    @Test fun iPhoneBuildsAndTestFlightAreLeftOut() {
        assertNull(Delivery.parse(jsonOf("id" to "d1", "kind" to "url", "platform" to "ios", "url" to "itms-services://?x")))
        assertNull(Delivery.parse(jsonOf("id" to "d2", "kind" to "testflight")))
        assertFalse(Delivery.isForAndroid(jsonOf("id" to "c1", "title" to "card", "platform" to "ios")))
        assertTrue(Delivery.isForAndroid(jsonOf("id" to "c2", "title" to "card")))
    }

    @Test fun aBuildSaysWhatItIsDoingAndHowItsFixGoes() {
        val d = Delivery.parse(dk.langkilde.mindmill.remote.parseJsonObject("""
            {"id": "d1", "kind": "apk", "state": "failed", "step": " ", "fixes": "d0",
             "fix": {"session": "s1", "title": "Fix the App build", "state": "needsYou", "next": "d2"}}
        """)!!)!!
        assertNull(d.step)
        assertEquals("d0", d.fixes)
        assertEquals(DeliveryFix("s1", "Fix the App build", DeliveryFix.State.NEEDS_YOU, "d2"), d.fix)
        assertTrue(d.wentWrong && d.fix!!.pending)
        assertNull(DeliveryFix.parse(jsonOf("state" to "working")))
        assertEquals(DeliveryFix.State.WORKING, DeliveryFix.parse(jsonOf("session" to "s", "state" to "somethingNew"))?.state)
    }

    @Test fun theFixedVersionOfABuildThisPhoneAskedToFixInstallsOnce() {
        fun d(id: String, fixes: String?, state: String) = Delivery(id, "s", "app", "apk", "App", null, 1, state = state, fixes = fixes)
        val list = listOf(d("new", "old", "sent"), d("other", "x", "sent"), d("building", "old", "building"), d("done", "old", "installed"))
        assertEquals(listOf("new"), Delivery.fixedToInstall(list, setOf("old"), emptySet()).map { it.id })
        assertTrue(Delivery.fixedToInstall(list, setOf("old"), setOf("new")).isEmpty())
        assertTrue(Delivery.fixedToInstall(list, emptySet(), emptySet()).isEmpty())
    }
}
