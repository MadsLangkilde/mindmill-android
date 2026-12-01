package dk.langkilde.mindmill.remote

import dk.langkilde.mindmill.store.PairingStore
import kotlinx.coroutines.CoroutineScope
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
    val nearby: StateFlow<List<MindmillLink>> = _nearby

    private val _connections = MutableStateFlow<Map<String, GuestConnection>>(emptyMap())
    val connections: StateFlow<Map<String, GuestConnection>> = _connections

    private var browsing = false

    /** The ones joined before, then new ones nearby. */
    fun all(): List<MindmillLink> = _saved.value + _nearby.value.filter { n -> _saved.value.none { it.id == n.id } }

    fun isSaved(id: String) = _saved.value.any { it.id == id }

    fun startBrowsing() {
        if (browsing || browser == null) return
        browsing = true
        browser.start { found -> nearbyFound(found) }
    }

    fun stopBrowsing() {
        if (!browsing) return
        browsing = false
        browser?.stop()
    }

    fun nearbyFound(found: List<MindmillLink>) {
        val own = ownFingerprints().map { it.lowercase() }.toSet()
        _nearby.value = found.filter { it.fingerprint !in own }.distinctBy { it.id }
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
