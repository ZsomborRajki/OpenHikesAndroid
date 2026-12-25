package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PlausibleElevationTest {
    @Test
    fun validatedAcceptsPlausibleBoundsAndDropsOutliers() {
        assertThat(PlausibleElevation.validated(535.0)).isEqualTo(535.0)
        assertThat(PlausibleElevation.validated(-500.0)).isEqualTo(-500.0)
        assertThat(PlausibleElevation.validated(9000.0)).isEqualTo(9000.0)
        assertThat(PlausibleElevation.validated(-501.0)).isNull()
        assertThat(PlausibleElevation.validated(9001.0)).isNull()
        assertThat(PlausibleElevation.validated(Double.NaN)).isNull()
    }
}
