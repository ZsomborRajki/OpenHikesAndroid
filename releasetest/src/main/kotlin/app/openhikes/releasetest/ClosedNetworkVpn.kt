package app.openhikes.releasetest

import android.content.Intent
import android.net.ProxyInfo
import android.net.VpnService
import android.os.Binder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd

/**
 * The closed network's device side: a VPN for the app alone, the only network it has while the
 * journey keeps the device offline ([NoSignal]). It hands the app an HTTP proxy, this process's
 * [ClosedNetworkProxy], and routes every address into an interface nothing answers: OkHttp sends
 * its requests to the proxy, and any packet the app sends anywhere else (a DNS query, a socket
 * that ignores the proxy) is read here, logged, and dropped.
 *
 * On the API 36 managed device a global HTTP proxy alone produced no requests. TileNetworkPolicy
 * needs a network with internet capability before the app asks for tiles. OkHttp picks up a global
 * proxy when the process starts and can prefer it over a VPN proxy, but on a live network anything
 * bypassing that proxy could reach the internet. This VPN supplies the capability while the radios
 * stay off and contains all traffic. The test certificate must be in the build because the system
 * image is read-only and the release configuration distrusts user-installed certificates.
 *
 * Started by [ClosedNetwork] through a bind with [ACTION_START]; Android binds the VPN itself with
 * [VpnService.SERVICE_INTERFACE], answered by the platform's own binder.
 */
class ClosedNetworkVpn : VpnService() {
    private var tunnel: ParcelFileDescriptor? = null
    private var reader: Thread? = null

    @Volatile
    private var running = false

    inner class Control : Binder() {
        /** Brings up the VPN for [app] alone, with [proxy] as its HTTP proxy; drops what bypasses it into [log]. */
        fun start(app: String, proxy: ClosedNetworkProxy, log: ClosedNetworkLog) {
            check(tunnel == null) { "The closed network is already up" }
            val established = Builder()
                .setSession("OpenHikes release journey")
                .addAllowedApplication(app)
                .addAddress(TUNNEL_IPV4, IPV4_PREFIX)
                .addAddress(TUNNEL_IPV6, IPV6_PREFIX)
                .addRoute("0.0.0.0", 0)
                .addRoute("::", 0)
                .setHttpProxy(ProxyInfo.buildDirectProxy(proxy.host, proxy.port))
                .setMetered(false)
                .setBlocking(false)
                .establish()
                ?: error("Android refused the closed network's VPN: is ACTIVATE_VPN allowed for the test APK?")
            tunnel = established
            running = true
            reader = Thread({ dropAll(established, log) }, "closed-network-drop").apply {
                isDaemon = true
                start()
            }
        }

        fun stop() {
            running = false
            reader?.join(STOP_TIMEOUT_MILLIS)
            reader = null
            tunnel?.let { runCatching { it.close() } }
            tunnel = null
        }
    }

    override fun onBind(intent: Intent?): IBinder? =
        if (intent?.action == ACTION_START) Control() else super.onBind(intent)

    override fun onRevoke() {
        Control().stop()
        super.onRevoke()
    }

    override fun onDestroy() {
        Control().stop()
        super.onDestroy()
    }

    // Waits on the interface a short while at a time, so stop() ends the loop without closing a
    // descriptor another thread is reading.
    private fun dropAll(tunnel: ParcelFileDescriptor, log: ClosedNetworkLog) {
        val packet = ByteArray(MAX_PACKET)
        val readable = StructPollfd().apply {
            fd = tunnel.fileDescriptor
            events = OsConstants.POLLIN.toShort()
        }
        while (running) {
            try {
                if (Os.poll(arrayOf(readable), POLL_MILLIS) == 0) continue
                val length = Os.read(tunnel.fileDescriptor, packet, 0, packet.size)
                if (length > 0) PacketSummary.of(packet, length)?.let(log::dropped)
            } catch (failure: ErrnoException) {
                if (failure.errno != OsConstants.EAGAIN && failure.errno != OsConstants.EINTR) return
            }
        }
    }

    companion object {
        const val ACTION_START = "app.openhikes.releasetest.CLOSED_NETWORK"

        // Documentation and unique-local ranges: never a real host's.
        private const val TUNNEL_IPV4 = "192.0.2.2"
        private const val IPV4_PREFIX = 32
        private const val TUNNEL_IPV6 = "fd00:6f68:6a3e::2"
        private const val IPV6_PREFIX = 128
        private const val MAX_PACKET = 32_767
        private const val POLL_MILLIS = 200
        private const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
