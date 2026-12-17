package app.openhikes.core.common.gpx

import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Test

class GpxCoordinateFormatTest {
    @Test
    fun writesEveryLongitudeInsideGpxRangeToSevenPlaces() {
        val cases = listOf(
            180.0 to "-180.0000000",
            179.99999999 to "-180.0000000",
            179.99999996 to "-180.0000000",
            179.99999994 to "179.9999999",
            179.9999999 to "179.9999999",
            -180.0 to "-180.0000000",
            -179.99999999 to "-180.0000000",
            -179.9999999 to "-179.9999999",
            12.7654321 to "12.7654321",
            -0.000002 to "-0.0000020",
            120.00000064999999 to "120.0000006",
            180.00000004 to "-180.0000000",
            -180.00000004 to "-180.0000000",
            190.0 to "-170.0000000",
            -190.0 to "170.0000000"
        )

        val written = cases.map { (degrees, _) -> GpxCoordinateFormat.longitude(degrees) }

        assertThat(written).containsExactlyElementsIn(cases.map { it.second }).inOrder()
    }

    @Test
    fun roundsLongitudeOnceExactlyAsLatitudeIsRounded() {
        for (degrees in listOf(47.71816765, -57.41586205, 82.09270215, -10.30400765, 179.99999985)) {
            assertThat(GpxCoordinateFormat.longitude(degrees))
                .isEqualTo(String.format(Locale.US, "%.7f", degrees))
        }
    }

    @Test
    fun ignoresCommaDecimalDefaultLocale() {
        val previousLocale = Locale.getDefault()
        Locale.setDefault(Locale.GERMANY)
        val written = try {
            GpxCoordinateFormat.longitude(179.99999999) to GpxCoordinateFormat.longitude(12.5)
        } finally {
            Locale.setDefault(previousLocale)
        }

        assertThat(written).isEqualTo("-180.0000000" to "12.5000000")
    }
}
