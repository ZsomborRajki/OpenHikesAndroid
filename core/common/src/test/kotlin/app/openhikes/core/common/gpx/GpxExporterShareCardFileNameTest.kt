package app.openhikes.core.common.gpx

import com.google.common.truth.Truth.assertThat
import java.time.ZoneId
import org.junit.Test

class GpxExporterShareCardFileNameTest {
    @Test
    fun namesShareCardAfterHikeTitleAndLocalWalkDate() {
        val walkedOnMillis = 1_781_258_400_000L // 2026-06-12 10:00 UTC

        val name = GpxExporter.shareCardFileName(
            hikeTitle = "Thumsee Loop",
            walkedAtEpochMillis = walkedOnMillis,
            zoneId = ZoneId.of("UTC")
        )

        assertThat(name).isEqualTo("Thumsee Loop-2026-06-12.jpeg")
    }

    @Test
    fun sanitizesReservedCharactersAndBoundsUtf8BytesOnGraphemeBoundaries() {
        val longTitle = "Up/Down: " + "⛰️".repeat(120)

        val name = GpxExporter.shareCardFileName(
            hikeTitle = longTitle,
            walkedAtEpochMillis = 1_781_258_400_000L,
            zoneId = ZoneId.of("UTC")
        )

        assertThat(name.toByteArray(Charsets.UTF_8).size).isAtMost(255)
        assertThat(name).doesNotContain("/")
        assertThat(name).doesNotContain(":")
        assertThat(name).endsWith("-2026-06-12.jpeg")
    }

    @Test
    fun fallsBackToHikeWhenTitleSanitizesToBlank() {
        val name = GpxExporter.shareCardFileName(
            hikeTitle = " ... ",
            walkedAtEpochMillis = 1_781_258_400_000L,
            zoneId = ZoneId.of("UTC")
        )

        assertThat(name).isEqualTo("Hike-2026-06-12.jpeg")
    }
}
