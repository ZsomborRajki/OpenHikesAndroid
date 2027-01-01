package app.openhikes.core.location

import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Android's own map of sea level, which the platform image under test carries. */
@RunWith(RobolectricTestRunner::class)
class AndroidGeoidModelTest {
    private val geoid = AndroidGeoidModel(ApplicationProvider.getApplicationContext())

    @Test
    fun aPlaceIsInMemoryOnlyOnceItWasRead() {
        assertThat(geoid.loadedHeight(THUMSEE_LATITUDE, THUMSEE_LONGITUDE)).isNull()

        val read = geoid.loadHeight(THUMSEE_LATITUDE, THUMSEE_LONGITUDE)

        assertThat(geoid.loadedHeight(THUMSEE_LATITUDE, THUMSEE_LONGITUDE)).isEqualTo(read)
        assertThat(read.errorMeters).isLessThan(1.0)
    }

    @Test
    fun seaLevelIsAboveTheEllipsoidInTheAlpsAndBelowItInTheEasternUnitedStates() {
        assertThat(geoid.loadHeight(THUMSEE_LATITUDE, THUMSEE_LONGITUDE).meters).isWithin(3.0).of(46.0)
        assertThat(geoid.loadHeight(40.0, -75.0).meters).isWithin(3.0).of(-34.0)
    }

    private companion object {
        const val THUMSEE_LATITUDE = 47.71842
        const val THUMSEE_LONGITUDE = 12.83177
    }
}
