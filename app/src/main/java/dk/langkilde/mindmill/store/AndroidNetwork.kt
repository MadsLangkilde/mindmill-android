package dk.langkilde.mindmill.store

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dk.langkilde.mindmill.remote.MindmillLink
import dk.langkilde.mindmill.remote.NearbyBrowser
import dk.langkilde.mindmill.remote.PersonSigner
import java.net.Inet4Address
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** The phone's Mindmill identity: a P-256 key made in the Android Keystore that never leaves it. */
class KeystoreSigner(override val name: String, override val email: String, private val alias: String = "mindmill.person") : PersonSigner {
    private val entry: KeyStore.PrivateKeyEntry by lazy {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(alias, null) as? KeyStore.PrivateKeyEntry) ?: run {
            val gen = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
            gen.initialize(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .build(),
            )
            gen.generateKeyPair()
            ks.getEntry(alias, null) as KeyStore.PrivateKeyEntry
        }
    }

    override val publicKey: String get() = Base64.encodeToString(entry.certificate.publicKey.encoded, Base64.NO_WRAP)

    override fun sign(data: ByteArray): String {
        val s = Signature.getInstance("SHA256withECDSA")
        s.initSign(entry.privateKey as PrivateKey)
        s.update(data)
        return Base64.encodeToString(s.sign(), Base64.NO_WRAP)
    }
}

/** Mindmills announced on the local network as `_mindmill._tcp`, resolved for their address and TXT record. */
class NsdNearbyBrowser(context: Context) : NearbyBrowser {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val found = ConcurrentHashMap<String, MindmillLink>()
    /** Android 14+: one live callback per service, so a moved or changed Mindmill updates itself. */
    private val watching = ConcurrentHashMap<String, NsdManager.ServiceInfoCallback>()
    private var listener: NsdManager.DiscoveryListener? = null
    private val executor = Executors.newSingleThreadExecutor()

    override fun start(found: (List<MindmillLink>) -> Unit) {
        val nsd = nsd ?: return
        fun publish() = found(this.found.values.toList())
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceFound(info: NsdServiceInfo) = resolve(info) { link ->
                this@NsdNearbyBrowser.found[info.serviceName] = link
                publish()
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                unwatch(info.serviceName)
                this@NsdNearbyBrowser.found.remove(info.serviceName)
                publish()
            }
        }
        listener = l
        runCatching { nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l) }
    }

    @Suppress("DEPRECATION")
    private fun resolve(info: NsdServiceInfo, done: (MindmillLink) -> Unit) {
        val nsd = nsd ?: return
        fun use(r: NsdServiceInfo) {
            val txt = r.attributes.mapValues { (_, v) -> v?.let { String(it, Charsets.UTF_8) } ?: "" }
            val host = if (Build.VERSION.SDK_INT >= 34) {
                r.hostAddresses.firstOrNull { it is Inet4Address }?.hostAddress ?: r.hostAddresses.firstOrNull()?.hostAddress
            } else r.host?.hostAddress
            MindmillLink.nearby(info.serviceName, txt, host, r.port)?.let(done)
        }
        if (Build.VERSION.SDK_INT >= 34) {
            if (watching.containsKey(info.serviceName)) return
            val cb = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) { watching.remove(info.serviceName) }
                override fun onServiceUpdated(r: NsdServiceInfo) = use(r)
                override fun onServiceLost() {}
                override fun onServiceInfoCallbackUnregistered() {}
            }
            watching[info.serviceName] = cb
            runCatching { nsd.registerServiceInfoCallback(info, executor, cb) }.onFailure { watching.remove(info.serviceName) }
        } else {
            runCatching {
                nsd.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                    override fun onServiceResolved(r: NsdServiceInfo) = use(r)
                })
            }
        }
    }

    private fun unwatch(name: String) {
        if (Build.VERSION.SDK_INT < 34) return
        watching.remove(name)?.let { cb -> runCatching { nsd?.unregisterServiceInfoCallback(cb) } }
    }

    override fun stop() {
        listener?.let { l -> runCatching { nsd?.stopServiceDiscovery(l) } }
        listener = null
        watching.keys.toList().forEach(::unwatch)
        found.clear()
    }

    companion object {
        const val SERVICE_TYPE = "_mindmill._tcp"
    }
}
