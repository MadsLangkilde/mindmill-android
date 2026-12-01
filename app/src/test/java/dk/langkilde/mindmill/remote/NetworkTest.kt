package dk.langkilde.mindmill.remote

import dk.langkilde.mindmill.store.MemoryKv
import dk.langkilde.mindmill.store.PairingStore
import dk.langkilde.mindmill.store.XorCipher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

class NetworkTest {
    private val fp = "ab".repeat(32)

    @Test
    fun invitesAndNearbyMindmillsBecomeLinks() {
        val l = MindmillLink.parseInvite("mindmill://join?v=1&hosts=10.0.0.2,mac.ts.net&port=7979&fp=$fp&invite=abc&name=Anna%27s%20Mac&owner=Anna")!!
        assertEquals(listOf("10.0.0.2", "mac.ts.net"), l.hosts)
        assertEquals(7979, l.port)
        assertEquals("abc", l.invite)
        assertEquals("Anna's Mac", l.name)
        assertEquals(fp.take(16), l.id)
        assertNull(MindmillLink.parseInvite("kb://join?fp=$fp&hosts=x"))
        assertNull(MindmillLink.parseInvite("mindmill://join?fp=$fp"))
        val n = MindmillLink.nearby("Anna's Mac", mapOf("fp" to fp.uppercase(), "owner" to "Anna"), "192.168.1.9", 7878)!!
        assertEquals(l.id, n.id)
        val m = l.merged(n)
        assertEquals("Anna's Mac", m.service)
        assertEquals(listOf("192.168.1.9"), m.hosts)
        assertEquals("abc", m.invite)
        assertEquals(l, MindmillLink.fromJson(l.toJson()))
    }

    @Test
    fun permissionsAndRolesReadAsTheMacStoresThem() {
        assertEquals(setOf(FactoryPermission.SEE, FactoryPermission.VIEW, FactoryPermission.CONTROL),
            FactoryPermission.normalized(setOf(FactoryPermission.CONTROL)))
        assertEquals(FactoryRole.OPERATOR, FactoryRole.matching(setOf(FactoryPermission.ANSWER, FactoryPermission.CONTROL)))
        assertTrue(FactoryRole.label(setOf(FactoryPermission.CONTROL)).startsWith("Custom"))
        val f = SharedFactory.parse(jsonOf("id" to "f", "name" to "API", "status" to "paused", "running" to true,
            "can" to listOf("see", "view", "answer", "control"),
            "questions" to listOf(jsonOf("id" to "q", "text" to "Which?", "options" to listOf("A", "B"), "workItem" to 12))))!!
        assertEquals("Operator", f.role)
        assertTrue(f.may(FactoryPermission.CONTROL))
        assertFalse(f.may(FactoryPermission.EDIT))
        assertEquals(12, f.questions.single().workItem)
    }

    @Test
    fun sharingRoundTripsAndNetworkInfoParses() {
        val s = FactorySharing("network", listOf(AccessRule("r", Audience("team", "alpha"), FactoryRole.VIEWER.permissions)), listOf("maxParallel"))
        assertEquals(s, FactorySharing.parse(s.toJson()))
        val n = NetworkInfo.parse(jsonOf(
            "owner" to jsonOf("name" to "Mads", "words" to "a b c d"),
            "settings" to jsonOf("joining" to "teamOrAsk", "advertise" to true, "defaults" to listOf(AccessRule("d", Audience.EVERYONE, FactoryRole.VIEWER.permissions).toJson())),
            "joiningChoices" to listOf(jsonOf("id" to "off", "title" to "Nobody")),
            "people" to listOf(jsonOf("id" to "k", "name" to "Anna", "status" to "approved", "connected" to listOf("Pixel"))),
            "requests" to listOf(jsonOf("id" to "r1", "name" to "Bo", "waiting" to true)),
        ))
        assertTrue(n.isOn)
        assertEquals(listOf("Pixel"), n.people.single().connected)
        assertEquals("Bo", n.requests.single().name)
        assertEquals(Audience.EVERYONE, n.defaults.single().who)
    }

    @Test
    fun theJoinProofIsWhatTheMacChecks() {
        assertEquals("mindmill-join-v1\nn1\nab", String(JoinProof.message("n1", "AB")))
        val gen = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
        val pair = gen.generateKeyPair()
        val pub = Base64.getEncoder().encodeToString(pair.public.encoded)
        val msg = JoinProof.message("nonce", fp)
        val sig = Signature.getInstance("SHA256withECDSA").apply { initSign(pair.private); update(msg) }.sign()
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(pub)))
        assertTrue(Signature.getInstance("SHA256withECDSA").apply { initVerify(key); update(msg) }.verify(sig))
        val id = JoinProof.keyId(pub)
        assertEquals(64, id.length)
        assertEquals(4, JoinProof.words(id).split(" ").size)
        assertEquals("acorn anchor apple arrow", JoinProof.words("00010203"))
    }

    @Test
    fun guestsKeepInvitesLeaveOutOwnMacsAndForget() {
        val kv = MemoryKv()
        val store = PairingStore(kv, XorCipher())
        val browser = object : NearbyBrowser {
            var foundSink: ((List<MindmillLink>) -> Unit)? = null
            override fun start(found: (List<MindmillLink>) -> Unit) { foundSink = found }
            override fun stop() {}
        }
        val g = Guests(store, CoroutineScope(Dispatchers.Unconfined), browser, { null }, { "Pixel" }, { setOf("cd".repeat(32)) }, { true })
        g.startBrowsing()
        browser.foundSink!!(listOf(
            MindmillLink.nearby("Anna's Mac", mapOf("fp" to fp), "10.0.0.2", 7878)!!,
            MindmillLink.nearby("My Mac", mapOf("fp" to "cd".repeat(32)), "10.0.0.3", 7878)!!,
        ))
        assertEquals(listOf("Anna's Mac"), g.nearby.value.map { it.name })
        val l = g.openInvite("mindmill://join?hosts=10.0.0.9&port=7878&fp=$fp&invite=xyz&name=Anna%27s%20Mac")!!
        assertEquals(listOf(l.id), PairingStore(kv, XorCipher()).loadLinks().map { it.id })
        assertEquals("xyz", g.saved.value.single().invite)
        assertEquals(1, g.all().size)
        g.forget(l.id)
        assertTrue(PairingStore(kv, XorCipher()).loadLinks().isEmpty())
    }
}
