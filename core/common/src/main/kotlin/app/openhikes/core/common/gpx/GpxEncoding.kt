package app.openhikes.core.common.gpx

import java.io.ByteArrayInputStream
import java.io.InputStreamReader
import java.io.Reader
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset

/**
 * Decodes a GPX file in the encoding it is written in, before the XML parser sees it: Android's reads
 * a stream of bytes as UTF-8 whatever the file declares, and so refused a file in ISO-8859-1 or
 * windows-1252 at its first accented letter.
 *
 * A byte order mark decides first, then the XML declaration, then UTF-8. A file that declares a
 * single-byte encoding but is valid UTF-8 throughout is read as UTF-8: a tool that saved UTF-8 under
 * an old declaration is common, and accented text in those encodings is practically never valid UTF-8.
 * Encodings of several bytes to a letter are believed, because a short name in one can be.
 */
internal object GpxEncoding {
    /** Fails with an `IOException` at the first byte that does not fit the encoding, and replaces none. */
    fun reader(bytes: ByteArray): Reader {
        val (mark, marked) = BYTE_ORDER_MARKS.firstOrNull { (mark, _) -> bytes.startsWith(mark) }
            ?: return InputStreamReader(ByteArrayInputStream(bytes), declaredCharset(bytes).newDecoder())
        // The mark is no part of the document: a parser given characters may refuse it.
        val unmarked = ByteArrayInputStream(bytes, mark.size, bytes.size - mark.size)
        return InputStreamReader(unmarked, marked.newDecoder())
    }

    private fun declaredCharset(bytes: ByteArray): Charset {
        val head = String(bytes, 0, minOf(bytes.size, MAX_DECLARATION_BYTES), Charsets.ISO_8859_1)
        val declaration = DECLARATION.find(head) ?: return Charsets.UTF_8
        val declared = runCatching { Charset.forName(declaration.groupValues[1]) }.getOrNull()
        return when {
            declared == null -> Charsets.UTF_8
            // The declaration was read as ASCII, so a file that claims UTF-16 here is not in it.
            String(bytes, 0, declaration.value.length, declared) != declaration.value -> Charsets.UTF_8
            declared.newEncoder().maxBytesPerChar() == 1f && isUtf8(bytes) -> Charsets.UTF_8
            else -> declared
        }
    }

    /** Decoded a buffer at a time, so that a large file is not held a second time. */
    private fun isUtf8(bytes: ByteArray): Boolean {
        val reader = InputStreamReader(ByteArrayInputStream(bytes), Charsets.UTF_8.newDecoder())
        val buffer = CharArray(DEFAULT_BUFFER_SIZE)
        return try {
            do {
                val count = reader.read(buffer)
            } while (count >= 0)
            true
        } catch (_: CharacterCodingException) {
            false
        }
    }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
        size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

    private const val MAX_DECLARATION_BYTES = 1024
    private val DECLARATION = Regex("""^<\?xml\s[^>]*?\sencoding\s*=\s*["']([A-Za-z][A-Za-z0-9._:-]*)["']""")
    private val BYTE_ORDER_MARKS: List<Pair<ByteArray, Charset>> =
        listOf(Charsets.UTF_8, Charsets.UTF_16LE, Charsets.UTF_16BE).map { "\uFEFF".toByteArray(it) to it }
}
