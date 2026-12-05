package dk.langkilde.mindmill.remote

import dk.langkilde.mindmill.delivery.Delivery
import dk.langkilde.mindmill.delivery.Diagnosis
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TestTargetTest {
    @Test fun readyMissingAndUnavailableTargets() {
        val r = parseJsonObject("""{"targets":[
            {"id":"android","title":"Android app","ready":true,"checklist":[{"id":"a","title":"Gradle","status":"ok"}]},
            {"id":"web","title":"Web preview","ready":false,"checklist":[{"title":"Build command","status":"missing"},{"title":"Port","status":"unknown"},{"title":"Tailscale","status":"missing","required":false},{"title":"Node","status":"ok"}]},
            {"id":"ios","title":"iPhone app","ready":true,"unavailable":"Needs a Mac with Xcode"},
            {"title":"no id"}
        ]}""")
        val t = TestTarget.list(r)
        assertEquals(listOf("android", "web", "ios"), t.map { it.id })
        assertTrue(t[0].canDeliver)
        assertNull(t[0].whyNot)
        assertEquals("Needs: Build command, Port", t[1].whyNot)
        assertEquals("Needs a Mac with Xcode", t[2].whyNot)
        assertTrue(TestTarget.list(parseJsonObject("{}")).isEmpty())
    }

    @Test fun aDeliverySaysWhetherItIsBuildingOrFailed() {
        val building = Delivery.parse(parseJsonObject("""{"id":"d1","target":"android","kind":"apk","title":"Android app","state":"building"}""")!!)!!
        assertTrue(building.isBuilding)
        val failed = Delivery.parse(parseJsonObject("""{"id":"d2","kind":"apk","title":"x","state":"failed","message":"Gradle failed.","created":1764400000}""")!!)!!
        assertTrue(failed.hasFailed)
        assertEquals("Gradle failed.", failed.message)
        assertEquals(1764400000.0, failed.created!!, 0.0)
    }

    @Test fun whatTheMacIsBuildingNow() {
        val r = parseJsonObject("""{"targets":[
            {"id":"android","title":"Android app","ready":true,"working":{"step":"Running the tests","since":1764400000}},
            {"id":"web","title":"Web","ready":true}
        ],"deliveries":[
            {"id":"d1","target":"web","kind":"url","title":"Web","state":"building"},
            {"id":"d0","target":"android","kind":"apk","title":"Android app","state":"failed",
             "diagnosis":{"title":"The code doesn't compile","detail":"Fix it in the session.","fixes":["retry","repair"]}}
        ]}""")
        val t = TestTarget.list(r)
        assertEquals(TestTarget.Working("Running the tests", 1764400000.0), t[0].working)
        assertNull(t[1].working)
        assertEquals(setOf("android", "web"), TestTarget.building(r))
        assertTrue(TestTarget.saysStates(r))
        assertTrue(TestTarget.saysStates(parseJsonObject("""{"deliveries":[]}""")))
        assertFalse(TestTarget.saysStates(parseJsonObject("""{"deliveries":[{"id":"x","kind":"apk","title":"x"}]}""")))
        assertEquals(TestTarget.Working(null, null), TestTarget.list(parseJsonObject("""{"targets":[{"id":"a","working":{}}]}""")).single().working)

        val failed = Delivery.parse(r.objects("deliveries")[1])!!
        assertEquals("The code doesn't compile", failed.diagnosis?.title)
        assertEquals(listOf(Diagnosis.Fix.RETRY, Diagnosis.Fix.REPAIR), failed.diagnosis?.fixes)
        assertNull(Delivery.parse(r.objects("deliveries")[0])!!.diagnosis)
    }

    @Test fun aLiveLogSaysSoAndAnOlderMacDoesnt() {
        assertTrue(BuildLog.parse(parseJsonObject("""{"log":"> Task :app:compile","live":true}""")!!).live)
        val done = BuildLog.parse(parseJsonObject("""{"log":"BUILD FAILED","firstError":" e: x "}""")!!)
        assertFalse(done.live)
        assertEquals("e: x", done.firstError)
    }

    @Test fun anOlderMacWithoutAnActionSaysItCantDoIt() {
        assertTrue(ActionOutcome(ActionOutcome.Status.FAILED, "I can't do test.repair.").isMissingAction("test.repair"))
        assertTrue(ActionOutcome(ActionOutcome.Status.FAILED, "I can’t do test.stop.").isMissingAction("test.stop"))
        assertFalse(ActionOutcome(ActionOutcome.Status.FAILED, "Nothing builds Android app now.").isMissingAction("test.stop"))
        assertFalse(ActionOutcome(ActionOutcome.Status.DONE, "I can't do test.stop.").isMissingAction("test.stop"))
    }
}
