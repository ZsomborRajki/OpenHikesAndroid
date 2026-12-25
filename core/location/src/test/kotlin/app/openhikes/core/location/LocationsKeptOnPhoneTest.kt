package app.openhikes.core.location

import android.location.Location
import android.location.LocationManager
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.model.DeviceMoment
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Which locations stay on the phone because *Background Trail Tracking* may have checked them. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocationsKeptOnPhoneTest {
    private val clock = TestClock()

    @Test
    fun withTheSwitchOnOnlyWhatIsMeasuredOnceTheAppIsOpenMayLeave() = runTest(UnconfinedTestDispatcher()) {
        val kept = keptOnPhone(UserSettings(backgroundTrailTrackingEnabled = true))
        val checked = locationNow()
        assertThat(kept.keeps(checked)).isTrue()

        clock.advanceBy(Duration.ofSeconds(1))
        kept.onAppForegrounded()
        assertThat(kept.keeps(checked)).isTrue()
        clock.advanceBy(Duration.ofSeconds(1))
        val measuredOpen = locationNow()
        assertThat(kept.keeps(measuredOpen)).isFalse()

        // The next visit: what came while the app was closed is the check's again.
        kept.onAppBackgrounded()
        clock.advanceBy(Duration.ofHours(1))
        val checkedAway = locationNow()
        assertThat(kept.keeps(checkedAway)).isTrue()
        clock.advanceBy(Duration.ofSeconds(1))
        kept.onAppForegrounded()
        assertThat(kept.keeps(checkedAway)).isTrue()
        assertThat(kept.keeps(locationNow())).isFalse()
    }

    @Test
    fun aScreenBuiltAgainIsStillTheSameVisit() = runTest(UnconfinedTestDispatcher()) {
        val kept = keptOnPhone(UserSettings(backgroundTrailTrackingEnabled = true))
        kept.onAppForegrounded()
        clock.advanceBy(Duration.ofSeconds(5))
        val measuredOpen = locationNow()
        clock.advanceBy(Duration.ofSeconds(5))

        // A rotation: the activity stops and starts, and only the start is told.
        kept.onAppForegrounded()

        assertThat(kept.keeps(measuredOpen)).isFalse()
    }

    @Test
    fun aHikerWhoNeverTurnedItOnHasNothingHeldBack() = runTest(UnconfinedTestDispatcher()) {
        val kept = keptOnPhone(UserSettings())
        val before = locationNow()
        clock.advanceBy(Duration.ofHours(3))

        assertThat(kept.keeps(before)).isFalse()
        kept.onAppForegrounded()
        assertThat(kept.keeps(before)).isFalse()
    }

    @Test
    fun turningItOffFreesOnlyWhatIsMeasuredAfterwards() = runTest(UnconfinedTestDispatcher()) {
        val checked = locationNow()
        clock.advanceBy(Duration.ofMinutes(5))
        val offAt = DeviceMoment(clock.monotonicMillis(), clock.bootCount())
        clock.advanceBy(Duration.ofHours(20))

        // A process started long after, with the switch off.
        val kept = keptOnPhone(UserSettings(backgroundTrailTrackingOffAt = offAt))

        assertThat(kept.keeps(checked)).isTrue()
        assertThat(kept.keeps(locationNow())).isFalse()
    }

    @Test
    fun aRestartOfThePhoneEndsWhatTheSwitchLeftBehind() = runTest(UnconfinedTestDispatcher()) {
        val offAt = DeviceMoment(clock.monotonicMillis(), clock.bootCount())
        clock.reboot(offFor = Duration.ofMinutes(1), upFor = Duration.ofMinutes(2))
        val kept = keptOnPhone(UserSettings(backgroundTrailTrackingOffAt = offAt))

        assertThat(kept.keeps(locationNow())).isFalse()
    }

    @Test
    fun aReadErrorKeepsLocationsOnThePhoneUntilTheSwitchCanBeChecked() = runTest(UnconfinedTestDispatcher()) {
        val stored = LocalFakeUserSettingsRepository(UserSettings())
        var reads = 0
        val settings = object : UserSettingsRepository by stored {
            override val trackingSettings = stored.userSettings.onStart {
                if (++reads == 1) throw IOException("Busy")
            }
        }
        val kept = LocationsKeptOnPhone(settings, clock, backgroundScope)

        assertThat(kept.keeps(locationNow())).isTrue()
        advanceTimeBy(TRACKING_READ_RETRY_MILLIS)
        runCurrent()
        assertThat(kept.keeps(locationNow())).isFalse()
    }

    @Test
    fun untilTheSettingsAreReadNothingLeavesAndAsksWait() = runTest(UnconfinedTestDispatcher()) {
        val stored = LocalFakeUserSettingsRepository(UserSettings(backgroundTrailTrackingEnabled = true))
        val read = CompletableDeferred<Unit>()
        val settings = object : UserSettingsRepository by stored {
            override val trackingSettings: Flow<UserSettings> = stored.userSettings.onStart { read.await() }
        }
        val kept = LocationsKeptOnPhone(settings, clock, backgroundScope)
        kept.onAppForegrounded()
        clock.advanceBy(Duration.ofSeconds(1))
        val waiting = backgroundScope.launch { kept.awaitSettings() }

        assertThat(kept.keeps(locationNow())).isTrue()
        assertThat(waiting.isCompleted).isFalse()

        read.complete(Unit)
        runCurrent()
        assertThat(waiting.isCompleted).isTrue()
        assertThat(kept.keeps(locationNow())).isFalse()
    }

    private fun TestScope.keptOnPhone(settings: UserSettings) =
        LocationsKeptOnPhone(LocalFakeUserSettingsRepository(settings), clock, backgroundScope)

    private fun locationNow(): Location = Location(LocationManager.FUSED_PROVIDER).apply {
        elapsedRealtimeNanos = clock.monotonicMillis() * NANOS_PER_MILLI
    }

    private companion object {
        const val NANOS_PER_MILLI = 1_000_000L
    }
}
