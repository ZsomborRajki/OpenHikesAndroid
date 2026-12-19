package app.openhikes.releasetest

import android.app.Instrumentation
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.IBinder
import androidx.test.uiautomator.UiDevice
import java.security.KeyFactory
import java.security.KeyStore
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/**
 * The only network the app has during [MinifiedReleaseNetworkJourneyTest]: the device stays
 * offline ([NoSignal]) while a VPN for the app alone ([ClosedNetworkVpn]) gives it a network
 * whose one way out is this process's HTTP proxy ([ClosedNetworkProxy]), which answers the app's
 * own hosts as [ServedPlan] says and never connects anywhere. So the journey reads no server, and
 * whatever the app asks that the journey did not plan for is refused and named in [log].
 *
 * The proxy speaks TLS with a certificate build-logic makes for each build, from the anchor only
 * the app's `benchmarkRelease` trusts, and only for [ServedHosts]; this APK carries its key as an
 * asset. Start it before the app's process, which reads its proxy when it starts.
 */
class ClosedNetwork(private val instrumentation: Instrumentation) : AutoCloseable {
    val log = ClosedNetworkLog()

    private val context: Context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private var proxy: ClosedNetworkProxy? = null
    private var connection: ServiceConnection? = null
    private var control: ClosedNetworkVpn.Control? = null
    private var consented = false

    fun start(app: String) {
        // The consent a hiker gives a VPN app, given through app ops so no dialog asks for it.
        consented = true
        device.executeShellCommand("appops set ${context.packageName} ACTIVATE_VPN allow")
        check(VpnService.prepare(context) == null) { "Android still asks for consent to the closed network's VPN" }

        val proxy = ClosedNetworkProxy(serverTls(), log).also { proxy = it }
        proxy.start()
        val control = bindVpn()
        awaitVpnWithInternet { control.start(app, proxy, log) }
    }

    /** Takes the VPN down, stops the proxy, and gives the consent back, whatever [start] got to. */
    override fun close() {
        runCatching { control?.stop() }
        connection?.let { runCatching { context.unbindService(it) } }
        try {
            proxy?.close()
        } finally {
            if (consented) device.executeShellCommand("appops set ${context.packageName} ACTIVATE_VPN default")
            consented = false
            control = null
            connection = null
            proxy = null
        }
    }

    private fun bindVpn(): ClosedNetworkVpn.Control {
        val bound = CountDownLatch(1)
        var control: ClosedNetworkVpn.Control? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                control = service as? ClosedNetworkVpn.Control
                bound.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) = Unit
        }
        val intent = Intent(ClosedNetworkVpn.ACTION_START).setClass(context, ClosedNetworkVpn::class.java)
        check(context.bindService(intent, connection, Context.BIND_AUTO_CREATE)) {
            "Could not bind the closed network's VPN"
        }
        this.connection = connection
        check(bound.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) { "The closed network's VPN service never bound" }
        return checkNotNull(control).also { this.control = it }
    }

    /**
     * Runs [establish], then waits until Android reports the VPN network it made with the internet
     * capability, which the app's tile policy asks of its network before any request.
     */
    private fun awaitVpnWithInternet(establish: () -> Unit) {
        val up = CountDownLatch(1)
        var seen: NetworkCapabilities? = null
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                seen = networkCapabilities
                if (networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) up.countDown()
            }
        }
        connectivity.registerNetworkCallback(request, callback)
        try {
            establish()
            check(up.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                seen?.let { "The closed network's VPN came up without internet, so the app would stay offline: $it" }
                    ?: "The closed network's VPN never came up"
            }
        } finally {
            connectivity.unregisterNetworkCallback(callback)
        }
    }

    /** TLS for the proxy's side of each tunnel: the build's journey certificate and its key, from this APK's assets. */
    private fun serverTls(): SSLContext {
        val assets = instrumentation.context.assets
        val chain: Array<Certificate> = assets.open("$ASSETS/server-chain.pem").use { input ->
            CertificateFactory.getInstance("X.509").generateCertificates(input).toTypedArray()
        }
        val names = (chain.first() as X509Certificate).subjectAlternativeNames.orEmpty().map { it[1] }
        check(names.containsAll(ServedHosts.ALL)) {
            "The build's journey certificate names $names, not every host the journey serves (${ServedHosts.ALL}): " +
                "build-logic's ReleaseJourneyCertificates.HOSTS and ServedHosts have drifted apart"
        }
        val keyBytes = assets.open("$ASSETS/server-key.pk8").use { it.readBytes() }
        val key = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(keyBytes))
        val password = CharArray(0)
        val keys = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry("journey", key, password, chain)
        }
        val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(keys, password)
        }
        return SSLContext.getInstance("TLS").apply { init(managers.keyManagers, null, null) }
    }

    private companion object {
        const val ASSETS = "release-journey"
        const val TIMEOUT_SECONDS = 15L
    }
}
