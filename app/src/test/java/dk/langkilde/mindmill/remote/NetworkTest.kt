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
        assertEquals(listOf("Anna's Mac", "My Mac"), g.found.value.map { it.name })
        val l = g.openInvite("mindmill://join?hosts=10.0.0.9&port=7878&fp=$fp&invite=xyz&name=Anna%27s%20Mac")!!
        assertEquals(listOf(l.id), PairingStore(kv, XorCipher()).loadLinks().map { it.id })
        assertEquals("xyz", g.saved.value.single().invite)
        assertEquals(1, g.all().size)
        g.forget(l.id)
        assertTrue(PairingStore(kv, XorCipher()).loadLinks().isEmpty())
    }

    @Test
    fun nearbyMindmillsSayWhoseTheyAreAndStopWithTheApp() {
        val mine = "cd".repeat(32)
        val other = "ef".repeat(32)
        val found = listOf(
            MindmillLink.nearby("Zed's Mac", mapOf("fp" to fp, "joining" to "off"), "10.0.0.2", 7878)!!,
            MindmillLink.nearby("Bo's Mac", mapOf("fp" to other, "joining" to "ask", "owner" to "Bo"), "10.0.0.4", 7878)!!,
            MindmillLink.nearby("Studio", mapOf("fp" to mine.uppercase()), "10.0.0.3", 7878)!!,
            MindmillLink.nearby("Desk", mapOf("fp" to "aa".repeat(32)), "10.0.0.5", 7878)!!,
        )
        val sorted = NearbyMindmill.of(found, setOf(mine, "aa".repeat(32)), mine, setOf(other.take(16)))
        assertEquals(listOf("Studio", "Desk", "Bo's Mac", "Zed's Mac"), sorted.map { it.link.name })
        assertEquals(
            listOf(NearbyMindmill.Kind.ACTIVE_MAC, NearbyMindmill.Kind.OWN_MAC, NearbyMindmill.Kind.JOINED, NearbyMindmill.Kind.NEW),
            sorted.map { it.kind },
        )
        assertFalse(found[0].takesOthers)
        assertTrue(found[1].takesOthers)
        assertTrue(found[2].takesOthers)
        assertEquals("ask", found[1].merged(found[1].copy(joining = null)).joining)
        assertFalse(found[1].toJson().containsKey("joining"))

        val stopped = mutableListOf<Boolean>()
        val browser = object : NearbyBrowser {
            var sink: ((List<MindmillLink>) -> Unit)? = null
            override fun start(found: (List<MindmillLink>) -> Unit) { sink = found; stopped += false }
            override fun stop() { stopped += true }
        }
        val g = Guests(PairingStore(MemoryKv(), XorCipher()), CoroutineScope(Dispatchers.Unconfined), browser, { null }, { "Pixel" }, { setOf(mine) }, { true })
        g.startBrowsing()
        g.startBrowsing()
        browser.sink!!(found)
        assertEquals(4, g.found.value.size)
        assertEquals(3, g.nearby.value.size)
        g.stopBrowsing()
        assertTrue(g.found.value.isEmpty() && g.nearby.value.isEmpty())
        g.startBrowsing()
        assertEquals(listOf(false, true, false), stopped)
    }

    @Test
    fun mindmillsFoundOnTheTailnetOrByName() {
        assertEquals("studio-mac" to 7878, MindmillProbe.parseTarget(" studio-mac "))
        assertEquals("100.64.0.2" to 7979, MindmillProbe.parseTarget("100.64.0.2:7979"))
        assertEquals("fd7a::1" to 7878, MindmillProbe.parseTarget("[fd7a::1]"))
        assertEquals("mac.tail1.ts.net" to 7878, MindmillProbe.parseTarget("wss://mac.tail1.ts.net/"))
        assertNull(MindmillProbe.parseTarget("two words"))
        assertNull(MindmillProbe.parseTarget("host:99999"))

        val asked = MindmillProbe.linkFrom(fp.uppercase(), jsonOf("name" to "Studio", "owner" to jsonOf("name" to "Bo"), "joining" to false), "studio-mac", 7878)
        assertEquals(MindmillLink(fp.take(16), "Studio", "Bo", null, listOf("studio-mac"), 7878, fp, joining = "off"), asked)
        assertEquals("studio-mac", MindmillProbe.linkFrom(fp, null, "studio-mac.tail1.ts.net", 7878).name)

        val viaMac = MindmillLink.fromNearby(jsonOf("fingerprint" to fp, "name" to "Studio", "owner" to "Bo", "hosts" to listOf("100.64.0.2", "studio.ts.net"),
            "port" to 7878, "takesOthers" to true, "via" to "tailscale"))!!
        assertEquals("on", viaMac.joining)
        assertTrue(viaMac.takesOthers)
        assertNull(MindmillLink.fromNearby(jsonOf("fingerprint" to fp, "hosts" to emptyList<String>())))

        val browser = object : NearbyBrowser {
            var sink: ((List<MindmillLink>) -> Unit)? = null
            override fun start(found: (List<MindmillLink>) -> Unit) { sink = found }
            override fun stop() {}
        }
        val g = Guests(PairingStore(MemoryKv(), XorCipher()), CoroutineScope(Dispatchers.Unconfined), browser, { null }, { "Pixel" }, { emptySet() }, { true })
        g.startBrowsing()
        g.foundByMac(listOf(viaMac))
        assertEquals(listOf("Studio"), g.nearby.value.map { it.name })
        browser.sink!!(listOf(MindmillLink.nearby("Studio", mapOf("fp" to fp, "joining" to "ask"), "192.168.1.5", 7878)!!))
        val merged = g.found.value.single()
        assertEquals(listOf("192.168.1.5", "100.64.0.2", "studio.ts.net"), merged.hosts)
        assertEquals("ask", merged.joining)
        g.stopBrowsing()
        assertEquals(listOf("100.64.0.2", "studio.ts.net"), g.found.value.single().hosts)
    }

    @Test
    fun macsOfferToPairOverTailscaleAndThePhoneSearchesItsTailnet() {
        val line = """{"expiresIn":540,"fp":"${fp.uppercase()}","hosts":["100.64.0.2","studio.ts.net"],"kind":"mindmill.pair","name":"Studio","owner":"Bo","port":7878,"v":1}"""
        val t0 = System.currentTimeMillis()
        val o = PairOffer.parse(line, t0)!!
        assertEquals(MindmillLink(fp.take(16), "Studio", "Bo", null, listOf("100.64.0.2", "studio.ts.net"), 7878, fp, pairing = "code"), o.link)
        assertTrue(o.live(t0 + 539_999))
        assertFalse(o.live(t0 + 540_000))
        assertNull(PairOffer.parse("""{"kind":"other","fp":"$fp","hosts":["a"],"port":1}""", 0))
        assertNull(PairOffer.parse("garbage", 0))
        assertFalse(o.link.pairsWithoutCode)
        assertTrue(PairOffer.parse(line.replace("\"v\":1", "\"v\":1,\"open\":true"), t0)!!.link.pairsWithoutCode)
        assertTrue(MindmillLink.nearby("Studio", mapOf("fp" to fp, "pair" to "open"), "10.0.0.2", 7878)!!.pairsWithoutCode)
        assertTrue(MindmillProbe.linkFrom(fp, jsonOf("pairing" to "open"), "studio", 7878).pairsWithoutCode)
        assertEquals("open", MindmillLink(fp.take(16), "S", fingerprint = fp).merged(MindmillLink(fp.take(16), "S", fingerprint = fp, pairing = "open")).pairing)
        assertTrue(PairOffer.fromTailnet(java.net.InetAddress.getByName("100.101.20.3")))
        assertFalse(PairOffer.fromTailnet(java.net.InetAddress.getByName("100.128.0.1")))
        assertFalse(PairOffer.fromTailnet(java.net.InetAddress.getByName("192.168.1.2")))
        assertTrue(PairOffer.fromTailnet(java.net.InetAddress.getByName("fd7a:115c:a1e0::1")))

        // The listener answers a Mac with the phone's name and hands the offer on.
        val got = java.util.concurrent.LinkedBlockingQueue<PairOffer>()
        val port = java.net.ServerSocket(0).use { it.localPort }
        val listener = PairOfferListener({ "Pixel 10" }, { got.add(it) }, port, allow = { true })
        listener.start()
        try {
            val reply = java.net.Socket("127.0.0.1", port).use { s ->
                s.getOutputStream().write((line + "\n").toByteArray())
                s.getInputStream().bufferedReader().readLine()
            }
            assertEquals("Pixel 10", parseJsonObject(reply).string("device"))
            assertEquals("Studio", got.poll(2, java.util.concurrent.TimeUnit.SECONDS)?.link?.name)
        } finally {
            listener.stop()
        }

        val kv = MemoryKv()
        val store = PairingStore(kv, XorCipher())
        val g = Guests(store, CoroutineScope(Dispatchers.Unconfined), null, { null }, { "Pixel" }, { emptySet() }, { true })
        g.offered(o, now = t0)
        assertEquals(listOf("Studio"), g.found.value.map { it.name })
        assertEquals(listOf(TailnetComputer("Studio", listOf("100.64.0.2", "studio.ts.net"))), PairingStore(kv, XorCipher()).loadTailnet())
        g.foundByMac(emptyList(), listOf(TailnetComputer("build", listOf("100.64.0.7")), TailnetComputer("studio", listOf("100.64.0.2"))))
        assertEquals(listOf("build", "studio"), g.knownComputers().map { it.name })

        val asked = mutableListOf<String>()
        kotlinx.coroutines.runBlocking {
            g.searchTailnet(now = t0 + 100_000) { h, p ->
                asked += h
                if (h == "100.64.0.7") Result.success(MindmillProbe.linkFrom("cd".repeat(32), null, h, p)) else Result.failure(Exception("no"))
            }
            g.searchTailnet(now = t0 + 110_000) { _, _ -> error("asked again within a minute") }
        }
        assertEquals(listOf("100.64.0.7", "100.64.0.2"), asked)
        assertTrue(g.found.value.any { it.fingerprint == "cd".repeat(32) && it.hosts == listOf("100.64.0.7") })
        val marked = NearbyMindmill.of(g.found.value, emptySet(), null, emptySet(), g.liveOffers(t0 + 1_000).map { it.link.id }.toSet())
        assertTrue(marked.first { it.link.name == "Studio" }.offering)
    }
}
