package app.openhikes.core.data

import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException

/**
 * Asks another app's document provider for one thing, whose every failure is an [IOException].
 *
 * Android hands the app that asks the runtime exceptions the provider throws in its own process, and
 * providers do throw them, for a document that is gone or a mode they do not support. Only the call
 * itself belongs in [ask]: a mistake of this app's is not the provider's, and must show.
 */
internal inline fun <T> askProvider(ask: () -> T): T = try {
    ask()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (@Suppress("TooGenericExceptionCaught") failure: RuntimeException) {
    throw IOException(failure)
}

/** Reads [document], which a provider opened. */
internal class ProviderInputStream(private val document: InputStream) : InputStream() {
    override fun read(): Int = askProvider { document.read() }

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int =
        askProvider { document.read(bytes, offset, length) }

    override fun close() = askProvider { document.close() }
}

/** Writes to [document], which a provider opened, and leaves it open: whoever opened it closes it. */
internal class ProviderOutputStream(val document: OutputStream, val verifyContents: Boolean) : OutputStream() {
    private val digest = if (verifyContents) MessageDigest.getInstance("SHA-256") else null
    private var written = 0L

    override fun write(byte: Int) {
        askProvider { document.write(byte) }
        digest?.update(byte.toByte())
        written++
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        askProvider { document.write(bytes, offset, length) }
        digest?.update(bytes, offset, length)
        written += length
    }

    /** For plain writes, check the same descriptor before the first byte and after syncing the last. */
    fun checkLength() {
        if (digest == null) return
        verify {
            val channel = (document as? FileOutputStream)?.channel
            if (channel == null || channel.position() != written || channel.size() != written) {
                throw IOException("Cannot verify the document length")
            }
        }
    }

    /** The descriptor can still match while the URI has come to name a different file. */
    fun checkPublished(open: () -> InputStream?) {
        val expected = digest?.digest() ?: return
        verify {
            // An empty read is indistinguishable from the stale view that allowed the fallback.
            val input = if (written == 0L) null else open()
            if (input == null) throw IOException("Cannot verify published backup bytes")
            input.use {
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var remaining = written
                while (remaining > 0) {
                    val count = it.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                    if (count <= 0) break
                    digest.update(buffer, 0, count)
                    remaining -= count
                }
                if (remaining != 0L || it.read() != -1 || !expected.contentEquals(digest.digest())) {
                    throw IOException("The published backup differs from the one written")
                }
            }
        }
    }

    /** A plain write that cannot be closed cannot be checked at its URI either. */
    fun closeDocument() {
        if (digest == null) askProvider { document.close() } else verify { document.close() }
    }

    private inline fun verify(check: () -> Unit) {
        try {
            askProvider(check)
        } catch (failure: IOException) {
            throw UnverifiedDocumentException(failure)
        }
    }

    override fun flush() = askProvider { document.flush() }

    override fun close() = flush()
}
