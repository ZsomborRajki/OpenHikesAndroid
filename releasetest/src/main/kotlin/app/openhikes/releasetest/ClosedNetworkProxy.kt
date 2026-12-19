package app.openhikes.releasetest

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket

/**
 * The HTTP proxy the closed network's VPN hands the app ([ClosedNetworkVpn]), listening on this
 * process's loopback, which only the device's own apps can reach.
 *
 * It never connects anywhere: it has no client socket. A tunnel (`CONNECT`) to a host the journey
 * serves ([ServedPlan.servesHost]) is answered by this process itself, over TLS with the build's
 * journey certificate, and each request in it by [ServedPlan]; a tunnel to any other host is
 * refused with `403 Forbidden`, and a plain-HTTP request with `405`. All of it goes to [log].
 */
class ClosedNetworkProxy(private val tls: SSLContext, private val log: ClosedNetworkLog) : AutoCloseable {
    private val server = ServerSocket(0, BACKLOG, InetAddress.getByAddress(LOOPBACK))
    private val workers = Executors.newCachedThreadPool()
    private val open = ConcurrentHashMap.newKeySet<Socket>()

    val host: String get() = server.inetAddress.hostAddress.orEmpty()
    val port: Int get() = server.localPort

    fun start() {
        workers.execute(::acceptAll)
    }

    override fun close() {
        server.close()
        open.forEach(::closeQuietly)
        workers.shutdownNow()
        workers.awaitTermination(CLOSE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    }

    private fun acceptAll() {
        while (!server.isClosed) {
            val socket = try {
                server.accept()
            } catch (_: IOException) {
                return
            }
            open += socket
            workers.execute { serve(socket) }
        }
    }

    private fun serve(socket: Socket) {
        try {
            socket.soTimeout = IDLE_TIMEOUT_MILLIS
            // Read unbuffered: after a tunnel's request the same socket carries the TLS handshake.
            val head = RequestHead.read(socket.getInputStream()) ?: return
            if (head.method == "CONNECT") {
                tunnel(socket, head.target)
            } else {
                val label = "${head.method} ${head.target}"
                log.answered(ServedAnswer(ServedAnswer.HTTP_BAD_METHOD, "", ByteArray(0), label))
                socket.getOutputStream().writeHead(ServedAnswer.HTTP_BAD_METHOD, "Method Not Allowed", close = true)
            }
        } catch (failure: IOException) {
            if (!server.isClosed) log.failed("a connection ended early (${failure.javaClass.simpleName})")
        } finally {
            open -= socket
            closeQuietly(socket)
        }
    }

    private fun tunnel(socket: Socket, authority: String) {
        val host = authority.substringBeforeLast(':').lowercase()
        val port = authority.substringAfterLast(':', missingDelimiterValue = "")
        if (!ServedPlan.servesHost(host) || port != HTTPS_PORT) {
            log.refusedTunnel(authority)
            socket.getOutputStream().writeHead(HTTP_FORBIDDEN, "Forbidden", close = true)
            return
        }
        socket.getOutputStream().apply {
            write("HTTP/1.1 200 Connection established\r\n\r\n".toByteArray(Charsets.US_ASCII))
            flush()
        }
        val secure = tls.socketFactory.createSocket(socket, host, socket.port, true) as SSLSocket
        open += secure
        try {
            secure.useClientMode = false
            try {
                secure.startHandshake()
            } catch (refused: SSLException) {
                // The app breaking off the handshake means it does not trust the journey's anchor.
                log.failed("TLS with $host: the app refused the journey's certificate (${refused.message})")
                return
            }
            answerAll(host, BufferedInputStream(secure.inputStream), BufferedOutputStream(secure.outputStream))
        } finally {
            open -= secure
            closeQuietly(secure)
        }
    }

    // HTTP/1.1 keeps the connection for the next request until either side closes it.
    private fun answerAll(host: String, input: InputStream, output: OutputStream) {
        while (true) {
            val head = RequestHead.read(input) ?: return
            input.skipFully(head.contentLength)
            val nowEpochSeconds = System.currentTimeMillis() / MILLIS_PER_SECOND
            val answer = ServedPlan.answer(head.method, host, head.target, nowEpochSeconds, head.acceptsGzip)
            log.answered(answer)
            output.writeHead(
                status = answer.status,
                reason = if (answer.isPlanned) "OK" else REASONS[answer.status].orEmpty(),
                close = head.closes,
                contentType = answer.contentType,
                contentEncoding = answer.contentEncoding,
                contentLength = answer.body.size
            )
            output.write(answer.body)
            output.flush()
            if (head.closes) return
        }
    }

    private fun OutputStream.writeHead(
        status: Int,
        reason: String,
        close: Boolean,
        contentType: String? = null,
        contentEncoding: String? = null,
        contentLength: Int = 0
    ) {
        val head = buildString {
            append("HTTP/1.1 $status $reason\r\n")
            contentType?.let { append("Content-Type: $it\r\n") }
            contentEncoding?.let { append("Content-Encoding: $it\r\n") }
            append("Content-Length: $contentLength\r\n")
            // Nothing the journey serves may outlive it in a cache of the app's.
            append("Cache-Control: no-store\r\n")
            append(if (close) "Connection: close\r\n" else "Connection: keep-alive\r\n")
            append("\r\n")
        }
        write(head.toByteArray(Charsets.US_ASCII))
        flush()
    }

    private fun InputStream.skipFully(count: Long) {
        var left = count
        while (left > 0) {
            val skipped = skip(left)
            if (skipped <= 0) {
                if (read() < 0) return
                left--
            } else {
                left -= skipped
            }
        }
    }

    private fun closeQuietly(socket: Socket) {
        runCatching { socket.close() }
    }

    /** A request's first line and the headers the proxy acts on. */
    private class RequestHead(
        val method: String,
        val target: String,
        val closes: Boolean,
        val contentLength: Long,
        val acceptsGzip: Boolean
    ) {
        companion object {
            /** Reads up to the blank line ending the head, one byte at a time; `null` at the end of the stream. */
            fun read(input: InputStream): RequestHead? {
                val bytes = ByteArrayOutputStream()
                var matched = 0
                while (matched < END_OF_HEAD.size) {
                    val next = input.read()
                    if (next < 0) return null
                    bytes.write(next)
                    matched = when {
                        next.toByte() == END_OF_HEAD[matched] -> matched + 1
                        next == '\r'.code -> 1
                        else -> 0
                    }
                    if (bytes.size() > MAX_HEAD_BYTES) throw IOException("A request head over $MAX_HEAD_BYTES bytes")
                }
                val lines = bytes.toString(Charsets.ISO_8859_1.name()).split("\r\n")
                val (method, target) = lines.first().split(' ').let { parts ->
                    if (parts.size < 2) throw IOException("A malformed request line")
                    parts[0] to parts[1]
                }
                val headers = lines.drop(1).filter { ':' in it }.associate { line ->
                    line.substringBefore(':').trim().lowercase() to line.substringAfter(':').trim()
                }
                return RequestHead(
                    method = method,
                    target = target,
                    closes = headers["connection"].equals("close", ignoreCase = true),
                    contentLength = headers["content-length"]?.toLongOrNull() ?: 0L,
                    acceptsGzip = ServedPlan.acceptsGzip(headers["accept-encoding"])
                )
            }

            private val END_OF_HEAD = "\r\n\r\n".toByteArray(Charsets.US_ASCII)
            private const val MAX_HEAD_BYTES = 64 * 1024
        }
    }

    private companion object {
        val LOOPBACK = byteArrayOf(127, 0, 0, 1)
        const val BACKLOG = 50
        const val HTTPS_PORT = "443"
        const val HTTP_FORBIDDEN = 403
        val REASONS = mapOf(
            ServedAnswer.HTTP_NOT_FOUND to "Not Found",
            ServedAnswer.HTTP_BAD_METHOD to "Method Not Allowed",
            ServedAnswer.HTTP_NOT_ACCEPTABLE to "Not Acceptable"
        )
        const val MILLIS_PER_SECOND = 1_000L

        // Longer than any wait of the journey's, so a kept connection is never cut while the app uses it.
        const val IDLE_TIMEOUT_MILLIS = 120_000
        const val CLOSE_TIMEOUT_SECONDS = 5L
    }
}
