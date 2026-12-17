package app.openhikes.feature.trailmaker

import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.TrailStopRole
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Formats with ICU, which a plain JVM test does not have.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailStopLineTest {
    private val metric = TrailStopLine(EnglishTrailStopWords, DistanceUnit.METRIC)
    private val imperial = TrailStopLine(EnglishTrailStopWords, DistanceUnit.IMPERIAL)
    private lateinit var savedLocale: Locale

    @Before
    fun pinLocale() {
        savedLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
    }

    @After
    fun restoreLocale() {
        Locale.setDefault(savedLocale)
    }

    @Test
    fun anUnnamedStopAlongTheWayIsCalledByItsHeightInTheChosenUnits() {
        val stop = TrailStopRole.Stop(number = 2)

        assertThat(metric.heading("", 1_420.4, stop)).isEqualTo("Point at 1,420 m")
        assertThat(imperial.heading("", 1_420.4, stop)).isEqualTo("Point at 4,660 ft")
        assertThat(metric.detail("", 1_420.4, stop, alongMeters = 2_400.0))
            .isEqualTo("Stop 2 · 2.4 km along the route")
        assertThat(metric.pinLabel("", 1_420.4, stop)).isEqualTo("Point at 1,420 m, Stop 2")
    }

    @Test
    fun anUnnamedStartKeepsItsRoleAndCarriesItsHeightUnderneath() {
        assertThat(metric.heading("", 612.0, TrailStopRole.Start)).isEqualTo("Start")
        assertThat(metric.detail("", 612.0, TrailStopRole.Start, alongMeters = 0.0)).isEqualTo("612 m")
        assertThat(metric.spokenDetail("", 612.0, TrailStopRole.Start, alongMeters = 0.0))
            .containsExactly("612 meters")
        assertThat(metric.pinLabel("", 612.0, TrailStopRole.Start)).isEqualTo("Start, 612 meters")
    }

    @Test
    fun aNamedStopSaysItsRoleAndHeightUnderItsName() {
        val end = TrailStopRole.End

        assertThat(metric.heading("Lakeshore Hut", 880.0, end)).isEqualTo("Lakeshore Hut")
        assertThat(metric.detail("Lakeshore Hut", 880.0, end, alongMeters = 1_500.0))
            .isEqualTo("Destination · 880 m · 1.5 km along the route")
        assertThat(metric.spokenDetail("Lakeshore Hut", 880.0, end, alongMeters = 1_500.0))
            .containsExactly("Destination", "880 meters", "1.5 km along the route").inOrder()
        assertThat(metric.pinLabel("Lakeshore Hut", 880.0, end)).isEqualTo("Lakeshore Hut, Destination, 880 meters")
    }

    @Test
    fun aStopWithNoNameAndNoHeightReadsAsItAlwaysHas() {
        val stop = TrailStopRole.Stop(number = 3)

        assertThat(metric.heading("", null, stop)).isEqualTo("Stop 3")
        assertThat(metric.detail("", null, stop, alongMeters = 0.0)).isNull()
        assertThat(metric.detail("", null, stop, alongMeters = 800.0)).isEqualTo("800 m along the route")
        assertThat(metric.pinLabel("", null, stop)).isEqualTo("Stop 3")
    }
}
