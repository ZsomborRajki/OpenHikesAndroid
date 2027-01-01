package app.openhikes.core.location

import android.Manifest
import android.app.Application
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingEnergyProfile
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.seaLevelHeights
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLocationManager
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowSystemClock

/**
 * What [AndroidLocationFeed] answers when the location Android has is one *Background Trail
 * Tracking* got: every answer may be sent on, to the forecast or the map, so never that one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidLocationFeedKeptOnPhoneTest {
    private lateinit var app: Application
    private lateinit var shadowLocationManager: ShadowLocationManager
    private lateinit var keptOnPhone: LocationsKeptOnPhone
    private val clock = object : OpenHikesClock {
        override fun now(): Instant = Instant.parse("2026-08-14T09:00:00Z")

        override fun monotonicMillis(): Long = SystemClock.elapsedRealtime()
    }

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        shadowLocationManager = Shadows.shadowOf(app.getSystemService(LocationManager::class.java))
        shadowLocationManager.setProviderEnabled(LocationManager.FUSED_PROVIDER, true)
        // The feed's updates prefer GPS; here everything comes from the one provider.
        shadowLocationManager.setProviderEnabled(LocationManager.GPS_PROVIDER, false)
    }

    @Test
    fun aLocationFromBeforeTheAppWasOpenedIsNoAnswer() = runTest {
        val feed = feed(tracking = true)
        shadowLocationManager.simulateLocation(locationAt(CHECKED))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        keptOnPhone.onAppForegrounded()

        assertThat(feed.lastKnownCoordinate()).isNull()
        assertThat(feed.freshLastKnownCoordinate()).isNull()
        // Sorting a list on the phone sends nothing.
        assertThat(feed.lastKnownCoordinate(staysOnPhone = true)).isEqualTo(CHECKED)

        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        shadowLocationManager.simulateLocation(locationAt(HERE))
        assertThat(feed.lastKnownCoordinate()).isEqualTo(HERE)
        assertThat(feed.freshLastKnownCoordinate()).isEqualTo(HERE)
    }

    /** Android answers a request for the current location with one it already had, if that is recent. */
    @Test
    fun theCheckedLocationAndroidAnswersWithIsPassedOverForTheNextOneMeasured() = runTest {
        for (ask in listOf(
            AndroidLocationFeed::requestFreshCoordinate,
            AndroidLocationFeed::requestCurrentCoordinate
        )) {
            val feed = feed(tracking = true)
            shadowLocationManager.simulateLocation(locationAt(CHECKED))
            ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
            keptOnPhone.onAppForegrounded()

            val answer = async { ask(feed) }
            runCurrent()
            ShadowLooper.idleMainLooper()
            runCurrent()
            assertThat(answer.isCompleted).isFalse()

            ShadowSystemClock.advanceBy(Duration.ofSeconds(3))
            shadowLocationManager.simulateLocation(locationAt(HERE))
            ShadowLooper.idleMainLooper()

            assertThat(answer.await()).isEqualTo(HERE)
            assertThat(shadowLocationManager.getLocationRequests(LocationManager.FUSED_PROVIDER)).isEmpty()
            ShadowSystemClock.advanceBy(Duration.ofHours(1))
        }
    }

    @Test
    fun withoutANewLocationTheAnswerIsNoneAndTheListeningEnds() = runTest {
        val feed = feed(tracking = true)
        shadowLocationManager.simulateLocation(locationAt(CHECKED))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        keptOnPhone.onAppForegrounded()

        val answer = async { feed.requestFreshCoordinate() }
        runCurrent()
        ShadowLooper.idleMainLooper()
        runCurrent()
        assertThat(shadowLocationManager.getLocationRequests(LocationManager.FUSED_PROVIDER)).hasSize(1)

        advanceTimeBy(Duration.ofMinutes(1).toMillis())
        assertThat(answer.isCompleted).isTrue()
        assertThat(answer.await()).isNull()
        assertThat(shadowLocationManager.getLocationRequests(LocationManager.FUSED_PROVIDER)).isEmpty()
    }

    /** With the app closed only the arrival check uses location, and what came then could not be used. */
    @Test
    fun leavingTheAppEndsTheLookupAndTheListeningAtOnce() = runTest {
        val feed = feed(tracking = true)
        shadowLocationManager.simulateLocation(locationAt(CHECKED))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        keptOnPhone.onAppForegrounded()
        val answer = async { feed.requestFreshCoordinate() }
        runCurrent()
        ShadowLooper.idleMainLooper()
        runCurrent()
        assertThat(shadowLocationManager.getLocationRequests(LocationManager.FUSED_PROVIDER)).hasSize(1)

        keptOnPhone.onAppBackgrounded()
        runCurrent()

        assertThat(shadowLocationManager.getLocationRequests(LocationManager.FUSED_PROVIDER)).isEmpty()
        assertThat(answer.isCompleted).isTrue()
        assertThat(answer.await()).isNull()
    }

    /** The hiker is gone again before the settings are read; the shell waits for those in a step of its own. */
    @Test
    fun aLookupThatWaitedForTheSettingsNeverStartsWithTheAppClosed() = runTest {
        val read = CompletableDeferred<Unit>()
        val feed = feed(tracking = false, settingsRead = read)
        keptOnPhone.onAppForegrounded()
        val lookup = async { feed.requestCurrentCoordinate() }
        val launchLookup = async { feed.freshLastKnownCoordinate() ?: feed.requestFreshCoordinate() }
        runCurrent()

        keptOnPhone.onAppBackgrounded()
        read.complete(Unit)
        runCurrent()

        assertThat(shadowLocationManager.getLocationRequests(LocationManager.FUSED_PROVIDER)).isEmpty()
        assertThat(lookup.await()).isNull()

        // The one only asked for since then looks once the hiker is back.
        keptOnPhone.onAppForegrounded()
        runCurrent()
        assertThat(shadowLocationManager.getLocationRequests(LocationManager.FUSED_PROVIDER)).hasSize(1)
        shadowLocationManager.simulateLocation(locationAt(HERE))
        ShadowLooper.idleMainLooper()
        assertThat(launchLookup.await()).isEqualTo(HERE)
    }

    @Test
    fun aFixMayLeaveOnlyWhenMeasuredWithTheAppOpen() = runTest {
        val feed = feed(tracking = true)
        val fixes = mutableListOf<LocationFix>()
        backgroundScope.launch { feed.fixes.collect { fixes += it } }
        runCurrent()
        feed.startUpdates(RecordingEnergyProfile.Precise)
        val checked = locationAt(CHECKED)
        ShadowSystemClock.advanceBy(Duration.ofMillis(300))
        keptOnPhone.onAppForegrounded()

        // Measured just before the app opened, delivered just after.
        shadowLocationManager.simulateLocation(checked)
        ShadowLooper.idleMainLooper()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        shadowLocationManager.simulateLocation(locationAt(HERE))
        ShadowLooper.idleMainLooper()
        runCurrent()

        // Both reach whoever confirms the arrival; only the second may be sent on.
        assertThat(fixes.map { it.latitude }).containsExactly(CHECKED.latitude, HERE.latitude).inOrder()
        assertThat(fixes.map(feed::mayLeavePhone)).containsExactly(false, true).inOrder()
    }

    /** The feed's own last fix, as a confirmation of an arrival leaves one with the app closed. */
    @Test
    fun aFixTheFeedTookWithTheAppClosedIsNoAnswerEither() = runTest {
        val feed = feed(tracking = true)
        feed.startUpdates(RecordingEnergyProfile.Precise)
        shadowLocationManager.simulateLocation(locationAt(CHECKED))
        ShadowLooper.idleMainLooper()
        feed.stopUpdates()
        // Android has none of its own left to give.
        shadowLocationManager.setProviderEnabled(LocationManager.FUSED_PROVIDER, false)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        keptOnPhone.onAppForegrounded()

        assertThat(feed.lastKnownCoordinate(staysOnPhone = true)).isEqualTo(CHECKED)
        assertThat(feed.lastKnownCoordinate()).isNull()
        assertThat(feed.freshLastKnownCoordinate()).isNull()
    }

    @Test
    fun withTheSwitchOffTheLastKnownLocationAnswersAsItAlwaysDid() = runTest {
        val feed = feed(tracking = false)
        shadowLocationManager.simulateLocation(locationAt(CHECKED))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        keptOnPhone.onAppForegrounded()

        assertThat(feed.lastKnownCoordinate()).isEqualTo(CHECKED)
        assertThat(feed.freshLastKnownCoordinate()).isEqualTo(CHECKED)
        assertThat(feed.requestFreshCoordinate()).isEqualTo(CHECKED)

        ShadowSystemClock.advanceBy(Duration.ofHours(2))
        assertThat(feed.lastKnownCoordinate()).isEqualTo(CHECKED)
        assertThat(feed.freshLastKnownCoordinate()).isNull()
    }

    private fun TestScope.feed(
        tracking: Boolean,
        settingsRead: Deferred<Unit> = CompletableDeferred(Unit)
    ): AndroidLocationFeed {
        val stored = LocalFakeUserSettingsRepository(UserSettings(backgroundTrailTrackingEnabled = tracking))
        val settings = object : UserSettingsRepository by stored {
            override val trackingSettings = stored.trackingSettings.onStart { settingsRead.await() }
        }
        keptOnPhone = LocationsKeptOnPhone(settings, clock, backgroundScope)
        runCurrent()
        return AndroidLocationFeed(app, HikeClock(clock), keptOnPhone, seaLevelHeights())
    }

    private fun locationAt(coordinate: GeoCoordinate): Location = Location(LocationManager.FUSED_PROVIDER).apply {
        latitude = coordinate.latitude
        longitude = coordinate.longitude
        accuracy = 20f
        time = 1L
        elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
    }

    private companion object {
        val CHECKED = GeoCoordinate(latitude = 47.71842, longitude = 12.83177)
        val HERE = GeoCoordinate(latitude = 47.5547, longitude = 12.9772)
    }
}
