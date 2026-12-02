package dk.langkilde.mindmill.remote

import dk.langkilde.mindmill.store.PairingStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Finds Mindmills announced nearby (`_mindmill._tcp`); Android's NSD on the phone, a fake in tests. */
interface NearbyBrowser {
    fun start(found: (List<MindmillLink>) -> Unit)
    fun stop()
}

/**
 * Other people's Mindmills: the ones joined before (kept), the ones nearby, and a connection to each the user opens.
 * The phone's own Macs aren't here: they stay in [RemoteConnection] with full access.
 */
class Guests(
    private val store: PairingStore,
    private val scope: CoroutineScope,
    private val browser: NearbyBrowser?,
    private val signer: () -> PersonSigner?,
    private val deviceName: () -> String,
    private val ownFingerprints: () -> Set<String>,
    private val ask: suspend (String) -> Boolean,
) {
    private val _saved = MutableStateFlow(store.loadLinks())
    val saved: StateFlow<List<MindmillLink>> = _saved

    private val _nearby = MutableStateFlow<List<MindmillLink>>(emptyList())
    /** Other people's Mindmills announced nearby: the phone's own Macs left out. */
    val nearby: StateFlow<List<MindmillLink>> = _nearby

    private val _found = MutableStateFlow<List<MindmillLink>>(emptyList())
    /** Every Mindmill announced nearby, the phone's own Macs included. */
    val found: StateFlow<List<MindmillLink>> = _found

    private val _connections = MutableStateFlow<Map<String, GuestConnection>>(emptyMap())
    val connections: StateFlow<Map<String, GuestConnection>> = _connections

    private var browsing = false
    private var announced: List<MindmillLink> = emptyList()
    private var viaMac: List<MindmillLink> = emptyList()
    private var probed: List<MindmillLink> = emptyList()
    private var computers: List<TailnetComputer> = store.loadTailnet()
    private var searchedAt = 0L

    private val _offers = MutableStateFlow<List<PairOffer>>(emptyList())
    /** Macs on the tailnet offering to pair right now (their pairing code shows). */
    val offers: StateFlow<List<PairOffer>> = _offers

    private val _searching = MutableStateFlow(false)
    /** Asking the tailnet computers the phone knows of for a Mindmill. */
    val searching: StateFlow<Boolean> = _searching

    /** The ones joined before, then new ones nearby. */
    fun all(): List<MindmillLink> = _saved.value + _nearby.value.filter { n -> _saved.value.none { it.id == n.id } }

    fun isSaved(id: String) = _saved.value.any { it.id == id }

    fun startBrowsing() {
        if (browsing || browser == null) return
        browsing = true
        browser.start { found -> nearbyFound(found) }
    }

    /** Stops looking while the app is in the background; what was found is looked for afresh next time. */
    fun stopBrowsing() {
        if (!browsing) return
        browsing = false
        browser?.stop()
        announced = emptyList()
        update()
    }

    fun nearbyFound(found: List<MindmillLink>) {
        announced = found.distinctBy { it.id }
        update()
    }

    /**
     * What the phone's Mac found on its network and tailnet (`network.nearby`): Bonjour doesn't cross Tailscale. The
     * tailnet's computers are kept, so the phone can ask them itself when no Mac is connected.
     */
    fun foundByMac(list: List<MindmillLink>, tailnet: List<TailnetComputer> = emptyList()) {
        viaMac = list.distinctBy { it.id }
        if (tailnet.isNotEmpty()) remember(tailnet)
        update()
    }

    /** A Mac offered to pair: listed while its code lasts, and its computer remembered for next time. */
    fun offered(o: PairOffer, now: Long = System.currentTimeMillis()) {
        _offers.value = _offers.value.filter { it.link.id != o.link.id && it.live(now) } + o
        remember(listOf(TailnetComputer(o.link.name, o.link.hosts)))
        update()
    }

    fun liveOffers(now: Long = System.currentTimeMillis()) = _offers.value.filter { it.live(now) }

    private fun remember(list: List<TailnetComputer>) {
        val next = list + computers.filter { c -> list.none { n -> n.hosts.any { it in c.hosts } } }
        if (next != computers) {
            computers = next
            store.saveTailnet(next)
        }
    }

    fun knownComputers(): List<TailnetComputer> = computers

    /**
     * Asks every tailnet computer the phone knows of whether a Mindmill runs there, at most once a minute unless
     * [force]d. Each one is asked directly: its certificate and `join.challenge`, nothing joined.
     */
    suspend fun searchTailnet(force: Boolean = false, now: Long = System.currentTimeMillis(),
                              probe: suspend (String, Int) -> Result<MindmillLink> = { h, p -> MindmillProbe.ask(h, p) }) {
        if (_searching.value || computers.isEmpty() || (!force && now - searchedAt < 60_000)) return
        _searching.value = true
        try {
            probed = coroutineScope {
                computers.map { c ->
                    async {
                        c.hosts.firstNotNullOfOrNull { h -> probe(h, MindmillProbe.DEFAULT_PORT).getOrNull() }
                            ?.copy(hosts = c.hosts)
                    }
                }.awaitAll().filterNotNull()
            }
            searchedAt = now
            update()
        } finally {
            _searching.value = false
        }
    }

    private fun update() {
        val own = ownFingerprints().map { it.lowercase() }.toSet()
        _found.value = merge(announced, viaMac, probed, liveOffers().map { it.link })
        _nearby.value = _found.value.filter { it.fingerprint !in own }
        var changed = false
        val next = _saved.value.map { s ->
            val n = _nearby.value.firstOrNull { it.id == s.id } ?: return@map s
            val m = s.merged(n.copy(invite = null))
            if (m != s) changed = true
            m
        }
        if (changed) {
            persist(next)
            next.forEach { l -> _connections.value[l.id]?.update(l) }
        }
    }

    /** One entry per Mindmill however it was found: the first way's name, every address, what it said about joining. */
    private fun merge(vararg lists: List<MindmillLink>): List<MindmillLink> {
        val out = LinkedHashMap<String, MindmillLink>()
        for (l in lists.flatMap { it }) {
            val had = out[l.id]
            out[l.id] = had?.copy(hosts = (had.hosts + l.hosts).distinct(), joining = had.joining ?: l.joining,
                owner = had.owner.ifBlank { l.owner }, pairing = l.pairing ?: had.pairing) ?: l
        }
        return out.values.toList()
    }

    /** Reconnects to the Mindmills joined before. */
    fun resume() = _saved.value.forEach { connection(it).connect() }

    fun connection(link: MindmillLink): GuestConnection = _connections.value[link.id] ?: GuestConnection(
        link, signer, deviceName(), scope, onLinkChanged = { save(it) }, ask = ask,
    ).also { _connections.value = _connections.value + (link.id to it) }

    fun connection(id: String): GuestConnection? = _connections.value[id]

    fun connect(link: MindmillLink): GuestConnection {
        save(link)
        val c = connection(_saved.value.first { it.id == link.id })
        c.update(_saved.value.first { it.id == link.id })
        c.connect()
        return c
    }

    /** An invite link opened or pasted: kept and connected. */
    fun openInvite(text: String): MindmillLink? {
        val link = MindmillLink.parseInvite(text) ?: return null
        val merged = _saved.value.firstOrNull { it.id == link.id }?.merged(link) ?: link
        connect(merged)
        return merged
    }

    fun forget(id: String) {
        _connections.value[id]?.disconnect()
        _connections.value = _connections.value - id
        persist(_saved.value.filter { it.id != id })
    }

    private fun save(link: MindmillLink) {
        val list = _saved.value
        val next = if (list.any { it.id == link.id }) list.map { if (it.id == link.id) it.merged(link).copy(invite = link.invite) else it } else list + link
        persist(next)
    }

    private fun persist(list: List<MindmillLink>) {
        _saved.value = list
        store.saveLinks(list)
    }
}

/** A Mindmill announced nearby, as this phone knows it. */
data class NearbyMindmill(val link: MindmillLink, val kind: Kind, val offering: Boolean = false) {
    enum class Kind {
        /** The Mac this phone uses now. */
        ACTIVE_MAC,
        /** Another Mac this phone is paired with. */
        OWN_MAC,
        /** Someone else's Mindmill the phone joined before. */
        JOINED,
        /** Someone else's Mindmill, or one of the user's Macs not paired yet: the phone can't tell which. */
        NEW,
    }

    companion object {
        /** [found] sorted the phone's own Macs first, then the ones joined before, then new ones, each by name. */
        fun of(found: List<MindmillLink>, paired: Set<String>, active: String?, joined: Set<String>, offering: Set<String> = emptySet()): List<NearbyMindmill> {
            val mine = paired.map { it.lowercase() }.toSet()
            return found.distinctBy { it.id }.map { l ->
                val kind = when {
                    active != null && l.fingerprint.equals(active, ignoreCase = true) -> Kind.ACTIVE_MAC
                    l.fingerprint.lowercase() in mine -> Kind.OWN_MAC
                    l.id in joined -> Kind.JOINED
                    else -> Kind.NEW
                }
                NearbyMindmill(l, kind, l.id in offering)
            }.sortedWith(compareBy({ it.kind.ordinal }, { !it.offering }, { it.link.name.lowercase() }))
        }
    }
}
