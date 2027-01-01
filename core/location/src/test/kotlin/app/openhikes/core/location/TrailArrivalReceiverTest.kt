package app.openhikes.core.location

import android.content.Intent
import android.location.Location
import android.location.LocationManager
import app.openhikes.core.common.HikeClock
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.seaLevelHeights
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailArrivalReceiverTest {
    private val clock = HikeClock(TestClock())

    @Test
    fun aBatchHandsOverItsNewestFix() {
        val intent = Intent(TrailArrivalReceiver.ACTION_FIX).putExtra(
            LocationManager.KEY_LOCATIONS,
            arrayOf(
                location(47.1, takenAt = 2_000L),
                location(47.3, takenAt = 9_000L),
                location(47.2, takenAt = 5_000L)
            )
        )

        val fix = TrailArrivalReceiver.newestFix(intent, clock, seaLevelHeights())

        assertThat(fix?.latitude).isEqualTo(47.3)
        assertThat(fix?.timestampEpochMillis).isEqualTo(clock.epochMillisAt(9_000L))
    }

    @Test
    fun aLoneFixIsHandedOver() {
        val intent = Intent(TrailArrivalReceiver.ACTION_FIX)
            .putExtra(LocationManager.KEY_LOCATION_CHANGED, location(46.5, takenAt = 3_000L))

        assertThat(TrailArrivalReceiver.newestFix(intent, clock, seaLevelHeights())?.latitude).isEqualTo(46.5)
    }

    @Test
    fun anythingElseIsIgnored() {
        val providerChange = Intent(
            TrailArrivalReceiver.ACTION_FIX
        ).putExtra(LocationManager.KEY_PROVIDER_ENABLED, false)
        val foreignAction = Intent("other.action")
            .putExtra(LocationManager.KEY_LOCATION_CHANGED, location(46.5, takenAt = 3_000L))

        assertThat(TrailArrivalReceiver.newestFix(providerChange, clock, seaLevelHeights())).isNull()
        assertThat(TrailArrivalReceiver.newestFix(foreignAction, clock, seaLevelHeights())).isNull()
    }

    /** Taken when elapsed realtime was [takenAt]; the satellites' time says the opposite order. */
    private fun location(latitude: Double, takenAt: Long): Location = Location(LocationManager.FUSED_PROVIDER).apply {
        this.latitude = latitude
        longitude = 11.0
        accuracy = 12f
        time = Long.MAX_VALUE - takenAt
        elapsedRealtimeNanos = takenAt * 1_000_000L
    }
}
