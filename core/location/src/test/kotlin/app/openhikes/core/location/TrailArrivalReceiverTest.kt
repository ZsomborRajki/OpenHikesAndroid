package app.openhikes.core.location

import android.content.Intent
import android.location.Location
import android.location.LocationManager
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailArrivalReceiverTest {
    @Test
    fun aBatchHandsOverItsNewestFix() {
        val intent = Intent(TrailArrivalReceiver.ACTION_FIX).putExtra(
            LocationManager.KEY_LOCATIONS,
            arrayOf(location(47.1, timeMillis = 2_000L), location(47.3, timeMillis = 9_000L), location(47.2, 5_000L))
        )

        val fix = TrailArrivalReceiver.newestFix(intent)

        assertThat(fix?.latitude).isEqualTo(47.3)
        assertThat(fix?.timestampEpochMillis).isEqualTo(9_000L)
    }

    @Test
    fun aLoneFixIsHandedOver() {
        val intent = Intent(TrailArrivalReceiver.ACTION_FIX)
            .putExtra(LocationManager.KEY_LOCATION_CHANGED, location(46.5, timeMillis = 3_000L))

        assertThat(TrailArrivalReceiver.newestFix(intent)?.latitude).isEqualTo(46.5)
    }

    @Test
    fun anythingElseIsIgnored() {
        val providerChange = Intent(
            TrailArrivalReceiver.ACTION_FIX
        ).putExtra(LocationManager.KEY_PROVIDER_ENABLED, false)
        val foreignAction = Intent("other.action")
            .putExtra(LocationManager.KEY_LOCATION_CHANGED, location(46.5, timeMillis = 3_000L))

        assertThat(TrailArrivalReceiver.newestFix(providerChange)).isNull()
        assertThat(TrailArrivalReceiver.newestFix(foreignAction)).isNull()
    }

    private fun location(latitude: Double, timeMillis: Long): Location =
        Location(LocationManager.FUSED_PROVIDER).apply {
            this.latitude = latitude
            longitude = 11.0
            accuracy = 12f
            time = timeMillis
        }
}
