package app.openhikes.core.common.gpx

import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportLimits
import app.openhikes.core.model.GpxTrack
import app.openhikes.core.testing.parseSingle
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.nio.charset.Charset
import org.junit.Test

/**
 * Which encoding a GPX file is read in. The JVM's XML parser would honor most declarations by itself;
 * `GpxEncodingInstrumentedTest` (`:app`) reads such files with Android's, which does not.
 */
class GpxEncodingTest {
    @Test
    fun aFileIsReadInTheEncodingItDeclares() {
        val names = mapOf(
            "ISO-8859-1" to "Großer Rundweg",
            "ISO-8859-2" to "Dolina Pięciu Stawów",
            "ISO-8859-15" to "Cœur des Alpes, 5 €",
            "windows-1250" to "Hřebenovka – Sněžka",
            "windows-1252" to "Höhenweg – 5 €"
        )

        names.forEach { (encoding, name) ->
            assertWithMessage(encoding).that(nameRead(gpx(encoding, name).toByteArray(Charset.forName(encoding))))
                .isEqualTo(name)
        }
    }

    @Test
    fun theDeclarationIsFoundHoweverItIsQuotedAndSpaced() {
        val file = gpx("x", NAME).replaceFirst(
            """<?xml version="1.0" encoding="x"?>""",
            "<?xml version='1.0'\n  encoding = 'iso-8859-1' standalone='yes' ?>"
        )

        assertThat(nameRead(file.toByteArray(Charsets.ISO_8859_1))).isEqualTo(NAME)
    }

    @Test
    fun aByteOrderMarkOutranksTheDeclaration() {
        val marked = "\uFEFF" + gpx("ISO-8859-1", NAME)

        listOf(Charsets.UTF_8, Charsets.UTF_16LE, Charsets.UTF_16BE).forEach { charset ->
            assertWithMessage(charset.name()).that(nameRead(marked.toByteArray(charset))).isEqualTo(NAME)
        }
    }

    @Test
    fun aFileThatNamesNoEncodingItCanBeInIsReadAsUtf8() {
        val undeclared = gpx("x", NAME).substringAfter("?>")
        // Some tools write UTF-16 above text they then save as UTF-8.
        val declared = listOf("no-such-encoding", "UTF-16", "US-ASCII").map { gpx(it, NAME) }

        (declared + undeclared).forEach { file ->
            assertWithMessage(file).that(nameRead(file.encodeToByteArray())).isEqualTo(NAME)
        }
    }

    @Test
    fun utf8UnderASingleByteDeclarationIsReadAsUtf8() {
        listOf("ISO-8859-1", "windows-1252", "ISO-8859-2").forEach { declared ->
            assertWithMessage(declared).that(nameRead(gpx(declared, "$NAME – 5 €").encodeToByteArray()))
                .isEqualTo("$NAME – 5 €")
        }
    }

    @Test
    fun oneByteThatIsNotUtf8KeepsTheDeclaredEncodingForTheWholeFile() {
        // "Ã¼" in ISO-8859-1 is the two bytes of a UTF-8 "ü"; the last letter of the name is not UTF-8.
        val bytes = gpx("ISO-8859-1", "Ã¼ ${"a".repeat(20_000)} ß").toByteArray(Charsets.ISO_8859_1)

        assertThat(nameRead(bytes)).startsWith("Ã¼ a")
    }

    @Test
    fun aMultiByteEncodingIsBelievedEvenWhereItsBytesAreValidUtf8() {
        // The two bytes of this letter in GBK are a "ȫ" in UTF-8.
        val name = "全"
        val bytes = gpx("GBK", name).toByteArray(Charset.forName("GBK"))

        assertThat(nameRead(bytes)).isEqualTo(name)
    }

    @Test
    fun bytesThatDoNotFitTheEncodingAreRefusedAndNeverReplaced() {
        val latinBytes = listOf("UTF-8", "no-such-encoding", "US-ASCII")
            .map { gpx(it, NAME).toByteArray(Charsets.ISO_8859_1) }
        // 0x81 is no character of windows-1252.
        val unmapped = gpx("windows-1252", "\u0081").toByteArray(Charsets.ISO_8859_1)
        val cutInTwo = ("\uFEFF" + gpx("UTF-16", NAME) + "\n").toByteArray(Charsets.UTF_16LE).dropLast(1).toByteArray()

        (latinBytes + listOf(unmapped, cutInTwo)).forEach { bytes ->
            assertThat(GpxParser.parseAll(bytes)).isEqualTo(GpxParseResult.Failure(GpxImportFailure.UNREADABLE))
        }
    }

    @Test
    fun theSizeLimitCountsTheFilesBytes() {
        val bytes = gpx("UTF-16", NAME).toByteArray(Charsets.UTF_16)

        assertThat(GpxParser.parseAll(bytes, GpxImportLimits(maxFileSizeBytes = bytes.size)))
            .isInstanceOf(GpxParseResult.Success::class.java)
        assertThat(GpxParser.parseAll(bytes, GpxImportLimits(maxFileSizeBytes = bytes.size - 1)))
            .isEqualTo(GpxParseResult.Failure(GpxImportFailure.TOO_LARGE))
    }

    private fun nameRead(bytes: ByteArray): String? =
        (GpxParser.parseSingle(bytes) as? GpxParseResult.Success<GpxTrack>)?.value?.name

    private fun gpx(declared: String, name: String): String =
        """<?xml version="1.0" encoding="$declared"?><gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">""" +
            """<trk><name>$name</name><trkseg><trkpt lat="47.63" lon="12.86"/><trkpt lat="47.64" lon="12.86"/>""" +
            "</trkseg></trk></gpx>"

    private companion object {
        const val NAME = "Großer Rundweg"
    }
}
