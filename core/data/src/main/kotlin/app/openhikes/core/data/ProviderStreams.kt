package app.openhikes.core.data

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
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
internal class ProviderOutputStream(private val document: OutputStream) : OutputStream() {
    override fun write(byte: Int) = askProvider { document.write(byte) }

    override fun write(bytes: ByteArray, offset: Int, length: Int) =
        askProvider { document.write(bytes, offset, length) }

    override fun flush() = askProvider { document.flush() }

    override fun close() = flush()
}
