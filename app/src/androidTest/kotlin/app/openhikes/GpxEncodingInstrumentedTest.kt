package app.openhikes

import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxTrack
import com.google.common.truth.Truth.assertThat
import java.nio.charset.Charset
import org.junit.Test

/**
 * Reads GPX files in the encodings older tools write with Android's own XML parser, which reads a stream
 * of bytes as UTF-8 whatever the file declares. The JVM's parser honors the declaration, so
 * `GpxEncodingTest` can't show that the app reads them on a phone.
 */
class GpxEncodingInstrumentedTest {
    @Test
    fun anIso88591FileIsReadByAndroidsParser() {
        assertThat(nameOfTrackIn("ISO-8859-1", "Großer Rundweg")).isEqualTo("Großer Rundweg")
    }

    @Test
    fun aWindows1252FileIsReadByAndroidsParser() {
        assertThat(nameOfTrackIn("windows-1252", "Höhenweg – 5 €")).isEqualTo("Höhenweg – 5 €")
    }

    @Test
    fun utf8AndUtf16FilesAreStillRead() {
        assertThat(nameOfTrackIn("UTF-8", "Großer Rundweg 🥾")).isEqualTo("Großer Rundweg 🥾")
        // Java's UTF-16 writes a byte order mark.
        assertThat(nameOfTrackIn("UTF-16", "Großer Rundweg 🥾")).isEqualTo("Großer Rundweg 🥾")
    }

    @Test
    fun utf8UnderASingleByteDeclarationIsReadAsUtf8() {
        listOf("ISO-8859-1", "windows-1252").forEach { declared ->
            assertThat(nameOfTrackIn(declared, "Großer Rundweg", written = "UTF-8")).isEqualTo("Großer Rundweg")
        }
    }

    @Test
    fun bytesThatAreNotOfTheDeclaredEncodingAreStillRefused() {
        val latinBytes = gpx(declared = "UTF-8", name = "Großer Rundweg").toByteArray(Charsets.ISO_8859_1)

        assertThat(GpxParser.parseAll(latinBytes)).isEqualTo(GpxParseResult.Failure(GpxImportFailure.UNREADABLE))
    }

    private fun nameOfTrackIn(declared: String, name: String, written: String = declared): String? {
        val result = GpxParser.parseAll(gpx(declared, name).toByteArray(Charset.forName(written)))
        assertThat(result).isInstanceOf(GpxParseResult.Success::class.java)
        return (result as GpxParseResult.Success<List<GpxTrack>>).value.single().name
    }

    private fun gpx(declared: String, name: String): String =
        """<?xml version="1.0" encoding="$declared"?><gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">""" +
            """<trk><name>$name</name><trkseg><trkpt lat="47.63" lon="12.86"/><trkpt lat="47.64" lon="12.86"/>""" +
            "</trkseg></trk></gpx>"
}
