package app.openhikes.core.network

import com.google.common.truth.Truth.assertThat
import java.io.Closeable
import java.io.FilterInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.net.SocketFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient

/**
 * Local loopback HTTP/1.1 server that stalls either before writing response headers or midway
 * through a response body until [close] opens its gate. Clients built by [client] count down
 * [readStalled] once they enter a socket read after receiving every byte sent before the stall —
 * a read only the gate or a cancelled call can end — and set [canceled] when OkHttp reports the
 * call cancelled.
 */
internal class StalledHttpServer private constructor(
    private val socketServer: ServerSocket,
    private val releaseGate: CountDownLatch,
    private val bytesBeforeStall: Long,
    private val thread: Thread
) : Closeable {
    val baseUrl: String = "http://127.0.0.1:${socketServer.localPort}"
    val readStalled = CountDownLatch(1)
    val canceled = AtomicBoolean(false)
    val gateOpen: Boolean get() = releaseGate.count == 0L

    fun url(path: String): String = "$baseUrl$path"

    /**
     * Waits for [job]'s client to enter the stalled read, cancels [job], and asserts that it ends
     * as a cancellation with its OkHttp call cancelled, well before any timeout and with the gate
     * still closed.
     */
    suspend fun assertCancelReleasesStalledRead(job: Deferred<*>) {
        assertThat(readStalled.await(5, TimeUnit.SECONDS)).isTrue()
        job.cancel()
        val failure = withTimeout(5_000L) {
            runCatching { job.await() }.exceptionOrNull()
        }
        assertThat(failure).isInstanceOf(CancellationException::class.java)
        assertThat(canceled.get()).isTrue()
        assertThat(gateOpen).isFalse()
    }

    fun client(): OkHttpClient = OkHttpClient.Builder()
        .readTimeout(60, TimeUnit.SECONDS)
        .socketFactory(StallObservingSocketFactory())
        .eventListener(
            object : EventListener() {
                override fun canceled(call: Call) {
                    canceled.set(true)
                }
            }
        )
        .build()

    override fun close() {
        releaseGate.countDown()
        runCatching { socketServer.close() }
        thread.join(5_000L)
    }

    private inner class StallObservingSocketFactory : SocketFactory() {
        override fun createSocket(): Socket = StallObservingSocket()

        override fun createSocket(host: String?, port: Int): Socket = unsupported()

        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
            unsupported()

        override fun createSocket(host: InetAddress?, port: Int): Socket = unsupported()

        override fun createSocket(
            address: InetAddress?,
            port: Int,
            localAddress: InetAddress?,
            localPort: Int
        ): Socket = unsupported()

        private fun unsupported(): Nothing = throw UnsupportedOperationException("OkHttp connects unconnected sockets")
    }

    private inner class StallObservingSocket : Socket() {
        private val observed by lazy { StallObservingInputStream(super.getInputStream()) }

        override fun getInputStream(): InputStream = observed
    }

    private inner class StallObservingInputStream(input: InputStream) : FilterInputStream(input) {
        private val received = AtomicLong(0L)

        override fun read(): Int {
            markIfStalled()
            return super.read().also { if (it >= 0) received.incrementAndGet() }
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            markIfStalled()
            return super.read(b, off, len).also { if (it > 0) received.addAndGet(it.toLong()) }
        }

        private fun markIfStalled() {
            if (received.get() >= bytesBeforeStall) readStalled.countDown()
        }
    }

    companion object {
        inline fun <T> withTestIoDispatcher(block: (CoroutineDispatcher) -> T): T =
            Executors.newCachedThreadPool().asCoroutineDispatcher().use(block)

        fun stallBeforeHeaders(): StalledHttpServer = start(ByteArray(0))

        fun stallMidBody(firstChunk: ByteArray, totalLength: Int): StalledHttpServer {
            val headers = "HTTP/1.1 200 OK\r\nContent-Length: $totalLength\r\n\r\n".toByteArray(Charsets.US_ASCII)
            return start(headers + firstChunk)
        }

        private fun start(bytesBeforeStall: ByteArray): StalledHttpServer {
            val socketServer = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
            val releaseGate = CountDownLatch(1)
            val thread = Thread {
                runCatching {
                    socketServer.accept().use { socket ->
                        val reader = socket.getInputStream().bufferedReader()
                        while (true) {
                            val line = reader.readLine()
                            if (line.isNullOrEmpty()) break
                        }
                        socket.getOutputStream().apply {
                            write(bytesBeforeStall)
                            flush()
                        }
                        releaseGate.await(15, TimeUnit.SECONDS)
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }
            return StalledHttpServer(socketServer, releaseGate, bytesBeforeStall.size.toLong(), thread)
        }
    }
}
