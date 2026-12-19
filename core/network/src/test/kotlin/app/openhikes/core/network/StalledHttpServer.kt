package app.openhikes.core.network

import java.io.Closeable
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher

/**
 * Local loopback HTTP/1.1 server that stalls either before writing response headers or midway
 * through a response body until [close] is called.
 */
internal class StalledHttpServer private constructor(
    private val socketServer: ServerSocket,
    private val releaseGate: CountDownLatch,
    val started: CountDownLatch,
    private val thread: Thread
) : Closeable {
    val baseUrl: String = "http://127.0.0.1:${socketServer.localPort}"

    fun url(path: String): String = "$baseUrl$path"

    override fun close() {
        releaseGate.countDown()
        runCatching { socketServer.close() }
        thread.join(5_000L)
    }

    companion object {
        inline fun <T> withTestIoDispatcher(block: (CoroutineDispatcher) -> T): T =
            Executors.newCachedThreadPool().asCoroutineDispatcher().use(block)

        fun stallBeforeHeaders(): StalledHttpServer = start {}

        fun stallMidBody(firstChunk: ByteArray, totalLength: Int): StalledHttpServer = start { output ->
            val headers = "HTTP/1.1 200 OK\r\nContent-Length: $totalLength\r\n\r\n"
            output.write(headers.toByteArray(Charsets.US_ASCII))
            output.write(firstChunk)
            output.flush()
        }

        private fun start(writeBeforeStall: (OutputStream) -> Unit): StalledHttpServer {
            val socketServer = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
            val started = CountDownLatch(1)
            val releaseGate = CountDownLatch(1)
            val thread = Thread {
                runCatching {
                    socketServer.accept().use { socket ->
                        val reader = socket.getInputStream().bufferedReader()
                        while (true) {
                            val line = reader.readLine()
                            if (line.isNullOrEmpty()) break
                        }
                        writeBeforeStall(socket.getOutputStream())
                        started.countDown()
                        releaseGate.await(15, TimeUnit.SECONDS)
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }
            return StalledHttpServer(socketServer, releaseGate, started, thread)
        }
    }
}
