package app.openhikes.core.network

import java.io.FilterInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/**
 * Sockets on which every answer comes only after [silence] has gone by, without any time passing:
 * the first read of a connection ends at once in the [SocketTimeoutException] a real socket would
 * throw when its `soTimeout` is shorter than that silence, and otherwise reads what the server sent.
 */
internal class SilentServerSocketFactory(silenceSeconds: Long) : SocketFactory() {
    private val silenceMillis = TimeUnit.SECONDS.toMillis(silenceSeconds)

    override fun createSocket(): Socket = SilentSocket()

    override fun createSocket(host: String?, port: Int): Socket = unsupported()

    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = unsupported()

    override fun createSocket(host: InetAddress?, port: Int): Socket = unsupported()

    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
        unsupported()

    private fun unsupported(): Nothing = throw UnsupportedOperationException("OkHttp connects unconnected sockets")

    private inner class SilentSocket : Socket() {
        private val patient by lazy { PatientInputStream(super.getInputStream()) }

        override fun getInputStream(): InputStream = patient

        private inner class PatientInputStream(input: InputStream) : FilterInputStream(input) {
            private var isSilent = true

            override fun read(): Int {
                sitOutSilence()
                return super.read()
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                sitOutSilence()
                return super.read(b, off, len)
            }

            private fun sitOutSilence() {
                if (!isSilent) return
                if (soTimeout in 1..<silenceMillis) throw SocketTimeoutException("Read timed out")
                isSilent = false
            }
        }
    }
}
