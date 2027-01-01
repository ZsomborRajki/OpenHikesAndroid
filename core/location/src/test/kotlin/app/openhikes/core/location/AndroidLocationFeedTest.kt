package app.openhikes.core.location

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingEnergyPolicy
import app.openhikes.core.model.RecordingEnergyProfile
import app.openhikes.core.model.RecordingFixPolicy
import app.openhikes.core.testing.seaLevelHeights
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidLocationFeedTest {
    private lateinit var context: Context
    private lateinit var shadowLocationManager: ShadowLocationManager
    private lateinit var feed: AndroidLocationFeed

    /** What the phone's own clock says, over the elapsed realtime fixes carry. */
    private val phoneTime: Instant = Instant.parse("2026-08-14T09:00:00Z")
    private val clock = HikeClock(
        object : OpenHikesClock {
            override fun now(): Instant = phoneTime

            override fun monotonicMillis(): Long = SystemClock.elapsedRealtime()
        }
    )

    /** Its background scope is the privacy gate's, and ends with the test. */
    private val testScope = TestScope(UnconfinedTestDispatcher())
    private val keptOnPhone = nothingKeptOnPhone(clock, testScope.backgroundScope)

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        context = app
        val manager = context.getSystemService(LocationManager::class.java)
        shadowLocationManager = Shadows.shadowOf(manager)
        shadowLocationManager.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        feed = AndroidLocationFeed(context, clock, keptOnPhone, seaLevelHeights())
    }

    @Test
    fun activeProfilesDeliverTimedStationarySamplesWhileAutoPausedAppliesDistanceFilter() = testScope.runTest {
        val collected = mutableListOf<LocationFix>()
        val collectJob = feed.fixes
            .onEach { collected.add(it) }
            .launchIn(CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        try {
            assertThat(feed.startUpdates(RecordingEnergyProfile.Precise))
                .isEqualTo(LocationRegistrationResult.Registered)
            assertThat(feed.activeProfile.value).isEqualTo(RecordingEnergyProfile.Precise)
            shadowLocationManager.simulateLocation(locationAt(47.71842, 12.83177, 1_000L))
            ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
            shadowLocationManager.simulateLocation(locationAt(47.71842, 12.83177, 3_000L))
            ShadowLooper.idleMainLooper()
            assertThat(collected).hasSize(2)

            val autoPaused = RecordingEnergyPolicy.profile(RecordingEnergyPolicy.Conditions(isAutoPaused = true))
            assertThat(feed.updateProfile(autoPaused))
                .isEqualTo(LocationRegistrationResult.Registered)
            assertThat(feed.activeProfile.value).isEqualTo(autoPaused)
            ShadowSystemClock.advanceBy(Duration.ofSeconds(6))
            shadowLocationManager.simulateLocation(locationAt(47.71842, 12.83177, 9_000L))
            ShadowSystemClock.advanceBy(Duration.ofSeconds(6))
            shadowLocationManager.simulateLocation(locationAt(47.71842, 12.83177, 15_000L))
            ShadowLooper.idleMainLooper()
            assertThat(collected).hasSize(3)
        } finally {
            feed.stopUpdates()
            collectJob.cancel()
        }
    }

    @Test
    fun presentButDisabledProvidersWaitForLocationWhileAnEnabledOneRegistersAndWaitsForAFix() = testScope.runTest {
        shadowLocationManager.setProviderEnabled(LocationManager.GPS_PROVIDER, false)
        shadowLocationManager.setProviderEnabled(LocationManager.FUSED_PROVIDER, false)
        val collected = mutableListOf<LocationFix>()
        val collectJob = feed.fixes
            .onEach { collected.add(it) }
            .launchIn(CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        try {
            assertThat(feed.startUpdates(RecordingEnergyProfile.Precise))
                .isEqualTo(LocationRegistrationResult.LocationOff)
            assertThat(feed.isLocationOff.value).isTrue()

            shadowLocationManager.setProviderEnabled(LocationManager.FUSED_PROVIDER, true)
            assertThat(feed.startUpdates(RecordingEnergyProfile.Precise))
                .isEqualTo(LocationRegistrationResult.Registered)
            assertThat(feed.isLocationOff.value).isFalse()
            assertThat(feed.activeProfile.value).isEqualTo(RecordingEnergyProfile.Precise)
            ShadowLooper.idleMainLooper()
            assertThat(collected).isEmpty()
        } finally {
            feed.stopUpdates()
            collectJob.cancel()
        }
    }

    @Test
    fun aProfileChangeWithLocationOffKeepsTheRequestAndFixesComeOnceItIsBackOn() = testScope.runTest {
        val collected = mutableListOf<LocationFix>()
        val collectJob = feed.fixes
            .onEach { collected.add(it) }
            .launchIn(CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        try {
            assertThat(feed.startUpdates(RecordingEnergyProfile.Precise))
                .isEqualTo(LocationRegistrationResult.Registered)

            switchLocation(on = false)
            val autoPaused = RecordingEnergyPolicy.profile(RecordingEnergyPolicy.Conditions(isAutoPaused = true))
            assertThat(feed.updateProfile(autoPaused)).isEqualTo(LocationRegistrationResult.LocationOff)
            assertThat(feed.activeProfile.value).isEqualTo(autoPaused)

            switchLocation(on = true)
            assertThat(feed.isLocationOff.value).isFalse()
            shadowLocationManager.simulateLocation(locationAt(47.71842, 12.83177, 9_000L))
            ShadowLooper.idleMainLooper()
            assertThat(collected).hasSize(1)
        } finally {
            feed.stopUpdates()
            collectJob.cancel()
        }
    }

    @Test
    fun theSwitchIsSeenWhileUpdatesRunAndIsNobodysBusinessOnceTheyEnd() = testScope.runTest {
        feed.startUpdates(RecordingEnergyProfile.Precise)
        assertThat(feed.isLocationOff.value).isFalse()

        switchLocation(on = false)
        assertThat(feed.isLocationOff.value).isTrue()
        switchLocation(on = true)
        assertThat(feed.isLocationOff.value).isFalse()

        switchLocation(on = false)
        feed.stopUpdates()
        assertThat(feed.isLocationOff.value).isFalse()
    }

    @Test
    fun locationTurnedOnWhileItIsAskedForIsSeenThoughAndroidSaysNothingOfIt() = testScope.runTest {
        val registrar = FakeLocationUpdateRegistrar(provider = LocationManager.GPS_PROVIDER, isEnabled = false)
        registrar.onRequested = { registrar.isEnabled = true }
        val seamFeed = feedOver(registrar)

        assertThat(seamFeed.startUpdates(RecordingEnergyProfile.Precise))
            .isEqualTo(LocationRegistrationResult.Registered)
        assertThat(seamFeed.isLocationOff.value).isFalse()
        seamFeed.stopUpdates()
    }

    @Test
    fun aNewFixSaysThatLocationIsOnThoughAndroidNeverDid() = testScope.runTest {
        val registrar = FakeLocationUpdateRegistrar(provider = LocationManager.GPS_PROVIDER)
        val seamFeed = feedOver(registrar)
        seamFeed.startUpdates(RecordingEnergyProfile.Precise)
        val listener = registrar.activeListeners.single()
        val beforeItWentOff = locationAt(47.71842, 12.83177, 1_000L)
        listener.onLocationChanged(beforeItWentOff)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        registrar.isEnabled = false
        listener.onProviderDisabled(LocationManager.GPS_PROVIDER)

        listener.onLocationChanged(beforeItWentOff)
        assertThat(seamFeed.isLocationOff.value).isTrue()

        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        listener.onLocationChanged(locationAt(47.71842, 12.83177, 11_000L))
        assertThat(seamFeed.isLocationOff.value).isFalse()
        seamFeed.stopUpdates()
    }

    @Test
    fun aLateOrRepeatedWordThatLocationWentOffIsNotTakenWhenItIsOn() = testScope.runTest {
        val registrar = FakeLocationUpdateRegistrar(provider = LocationManager.GPS_PROVIDER)
        val seamFeed = feedOver(registrar)
        seamFeed.startUpdates(RecordingEnergyProfile.Precise)

        repeat(2) { registrar.activeListeners.single().onProviderDisabled(LocationManager.GPS_PROVIDER) }

        assertThat(seamFeed.isLocationOff.value).isFalse()
        seamFeed.stopUpdates()
    }

    @Test
    fun locationBackThroughAnotherProviderIsSeenByItsBroadcastAndListenedTo() = testScope.runTest {
        shadowLocationManager.setProviderEnabled(LocationManager.GPS_PROVIDER, false)
        shadowLocationManager.setProviderEnabled(LocationManager.FUSED_PROVIDER, false)
        val collected = mutableListOf<LocationFix>()
        val collectJob = feed.fixes
            .onEach { collected.add(it) }
            .launchIn(CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        try {
            feed.startUpdates(RecordingEnergyProfile.Precise)
            assertThat(feed.isLocationOff.value).isTrue()

            shadowLocationManager.setProviderEnabled(LocationManager.FUSED_PROVIDER, true)
            context.sendBroadcast(Intent(LocationManager.MODE_CHANGED_ACTION))
            ShadowLooper.idleMainLooper()

            assertThat(feed.isLocationOff.value).isFalse()
            val location = locationAt(47.71842, 12.83177, 9_000L).apply { provider = LocationManager.FUSED_PROVIDER }
            shadowLocationManager.simulateLocation(location)
            ShadowLooper.idleMainLooper()
            assertThat(collected).hasSize(1)
        } finally {
            feed.stopUpdates()
            collectJob.cancel()
        }
    }

    @Test
    fun updatesWithAnEndAreEndedByThePlatformInTheTimeThatIsLeft() = testScope.runTest {
        val registrar = FakeLocationUpdateRegistrar(provider = LocationManager.GPS_PROVIDER)
        val seamFeed = AndroidLocationFeed(
            context = context,
            clock = clock,
            keptOnPhone = keptOnPhone,
            heights = seaLevelHeights(),
            registrar = registrar,
            permissionReader = { LocationPermissionStatus.GRANTED_FINE }
        )
        val ending = RecordingEnergyProfile.Precise.copy(endsAtElapsedMillis = SystemClock.elapsedRealtime() + 900_000L)

        seamFeed.startUpdates(ending)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(5))
        // Asked for again, as when the app comes to the front, they end no later than before.
        seamFeed.startUpdates(ending)
        seamFeed.startUpdates(RecordingEnergyProfile.Precise)

        assertThat(registrar.requests.map { it.request.durationMillis })
            .containsExactly(900_000L, 600_000L, Long.MAX_VALUE)
            .inOrder()
    }

    @Test
    fun missingProviderReturnsUnavailableWithoutPublishingProfileOrGhostListener() = testScope.runTest {
        val registrar = FakeLocationUpdateRegistrar(provider = null)
        val seamFeed = AndroidLocationFeed(
            context = context,
            clock = clock,
            keptOnPhone = keptOnPhone,
            heights = seaLevelHeights(),
            registrar = registrar,
            permissionReader = { LocationPermissionStatus.GRANTED_FINE }
        )

        val result = seamFeed.startUpdates(RecordingEnergyProfile.Precise)

        assertThat(result).isInstanceOf(LocationRegistrationResult.ProviderUnavailable::class.java)
        assertThat(seamFeed.activeProfile.value).isNull()
        assertThat(registrar.activeListeners).isEmpty()
    }

    @Test
    fun permissionRevokedAtRegistrationReturnsPermissionDeniedWithoutProfileOrGhostListener() = testScope.runTest {
        var permission = LocationPermissionStatus.GRANTED_FINE
        val registrar = FakeLocationUpdateRegistrar(
            provider = LocationManager.GPS_PROVIDER,
            requestFailure = {
                permission = LocationPermissionStatus.DENIED
                SecurityException("Fine location revoked")
            }
        )
        val seamFeed = AndroidLocationFeed(
            context = context,
            clock = clock,
            keptOnPhone = keptOnPhone,
            heights = seaLevelHeights(),
            registrar = registrar,
            permissionReader = { permission }
        )

        val result = seamFeed.startUpdates(RecordingEnergyProfile.Precise)

        assertThat(result).isEqualTo(LocationRegistrationResult.PermissionDenied(LocationPermissionStatus.DENIED))
        assertThat(seamFeed.activeProfile.value).isNull()
        assertThat(registrar.activeListeners).isEmpty()
    }

    @Test
    fun providerDisappearingDuringProfileReplacementRemovesOldListenerAndClearsProfile() = testScope.runTest {
        val registrar = FakeLocationUpdateRegistrar(provider = LocationManager.GPS_PROVIDER)
        val seamFeed = AndroidLocationFeed(
            context = context,
            clock = clock,
            keptOnPhone = keptOnPhone,
            heights = seaLevelHeights(),
            registrar = registrar,
            permissionReader = { LocationPermissionStatus.GRANTED_FINE }
        )

        assertThat(seamFeed.startUpdates(RecordingEnergyProfile.Precise))
            .isEqualTo(LocationRegistrationResult.Registered)
        assertThat(registrar.activeListeners).hasSize(1)
        val firstListener = registrar.activeListeners.single()

        registrar.requestFailure = { IllegalArgumentException("Provider gps no longer exists") }
        val autoPaused = RecordingEnergyPolicy.profile(RecordingEnergyPolicy.Conditions(isAutoPaused = true))
        val replaceResult = seamFeed.updateProfile(autoPaused)

        assertThat(replaceResult).isInstanceOf(LocationRegistrationResult.ProviderUnavailable::class.java)
        assertThat(seamFeed.activeProfile.value).isNull()
        assertThat(registrar.activeListeners).isEmpty()
        assertThat(registrar.removedListeners).containsExactly(firstListener)
    }

    @Test
    fun successfulRetryAfterFailureRegistersSingleListenerAndPreservesRequestParameters() = testScope.runTest {
        val registrar = FakeLocationUpdateRegistrar(provider = null)
        val seamFeed = AndroidLocationFeed(
            context = context,
            clock = clock,
            keptOnPhone = keptOnPhone,
            heights = seaLevelHeights(),
            registrar = registrar,
            permissionReader = { LocationPermissionStatus.GRANTED_FINE }
        )
        val collected = mutableListOf<LocationFix>()
        val collectJob = seamFeed.fixes
            .onEach { collected.add(it) }
            .launchIn(CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        try {
            assertThat(seamFeed.startUpdates(RecordingEnergyProfile.Precise))
                .isInstanceOf(LocationRegistrationResult.ProviderUnavailable::class.java)
            assertThat(seamFeed.activeProfile.value).isNull()
            assertThat(registrar.activeListeners).isEmpty()

            registrar.provider = LocationManager.GPS_PROVIDER
            assertThat(seamFeed.startUpdates(RecordingEnergyProfile.Precise))
                .isEqualTo(LocationRegistrationResult.Registered)
            assertThat(seamFeed.activeProfile.value).isEqualTo(RecordingEnergyProfile.Precise)
            assertThat(registrar.activeListeners).hasSize(1)

            val preciseRequest = registrar.requests.last().request
            assertThat(preciseRequest.quality).isEqualTo(LocationRequest.QUALITY_HIGH_ACCURACY)
            assertThat(preciseRequest.intervalMillis)
                .isEqualTo(RecordingEnergyProfile.Precise.updateIntervalMillis)
            assertThat(preciseRequest.minUpdateIntervalMillis)
                .isEqualTo(RecordingEnergyProfile.Precise.updateIntervalMillis)
            assertThat(preciseRequest.minUpdateDistanceMeters).isEqualTo(0f)

            registrar.activeListeners.single().onLocationChanged(locationAt(47.71842, 12.83177, 1_000L))
            assertThat(collected).hasSize(1)

            val autoPaused = RecordingEnergyPolicy.profile(RecordingEnergyPolicy.Conditions(isAutoPaused = true))
            assertThat(seamFeed.updateProfile(autoPaused))
                .isEqualTo(LocationRegistrationResult.Registered)
            val pausedRequest = registrar.requests.last().request
            assertThat(pausedRequest.quality).isEqualTo(LocationRequest.QUALITY_HIGH_ACCURACY)
            assertThat(pausedRequest.intervalMillis).isEqualTo(autoPaused.updateIntervalMillis)
            assertThat(pausedRequest.minUpdateIntervalMillis).isEqualTo(autoPaused.updateIntervalMillis)
            assertThat(pausedRequest.minUpdateDistanceMeters).isEqualTo(25f)

            seamFeed.updateProfile(RecordingEnergyProfile.PausedWatch)
            assertThat(registrar.requests.last().request.minUpdateDistanceMeters).isEqualTo(100f)

            val battery = RecordingEnergyPolicy.Conditions(isLowPowerModeEnabled = true)
            seamFeed.updateProfile(RecordingEnergyPolicy.profile(battery))
            val conserving = registrar.requests.last().request
            assertThat(conserving.intervalMillis).isEqualTo(3_000L)
            assertThat(conserving.quality).isEqualTo(LocationRequest.QUALITY_HIGH_ACCURACY)
            assertThat(conserving.minUpdateDistanceMeters).isEqualTo(0f)
        } finally {
            seamFeed.stopUpdates()
            collectJob.cancel()
        }
    }

    @Test
    fun aFreshFixIsKeptHoweverFarTheSatellitesTimeIsFromThePhones() = testScope.runTest {
        for (secondsApart in listOf(-600L, -6L, 31L, 600L)) {
            val fix = deliver(satelliteTimeMillis = phoneTime.minusSeconds(secondsApart).toEpochMilli())

            assertWithMessage("phone $secondsApart s ahead").that(isAccepted(fix)).isTrue()
            assertWithMessage("phone $secondsApart s ahead").that(fix.timestampEpochMillis)
                .isEqualTo(phoneTime.toEpochMilli())
        }
    }

    @Test
    fun aFixThatIsOldByElapsedRealtimeIsRefusedThoughItsSatelliteTimeIsThePhones() = testScope.runTest {
        val fix = deliver(satelliteTimeMillis = phoneTime.toEpochMilli(), age = Duration.ofSeconds(31))

        assertThat(isAccepted(fix)).isFalse()
    }

    private fun isAccepted(fix: LocationFix): Boolean = RecordingFixPolicy.accepts(
        fix = fix,
        afterPrevious = null,
        nowEpochMillis = clock.nowEpochMillis()
    )

    /** What the feed hands on for a location taken [age] ago, which the satellites timed otherwise. */
    private fun TestScope.deliver(satelliteTimeMillis: Long, age: Duration = Duration.ZERO): LocationFix {
        val registrar = FakeLocationUpdateRegistrar(provider = LocationManager.GPS_PROVIDER)
        val seamFeed = AndroidLocationFeed(
            context = context,
            clock = clock,
            keptOnPhone = keptOnPhone,
            heights = seaLevelHeights(),
            registrar = registrar,
            permissionReader = { LocationPermissionStatus.GRANTED_FINE }
        )
        val collected = mutableListOf<LocationFix>()
        val collectJob = seamFeed.fixes
            .onEach { collected.add(it) }
            .launchIn(CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        try {
            seamFeed.startUpdates(RecordingEnergyProfile.Precise)
            val location = locationAt(47.71842, 12.83177, satelliteTimeMillis)
            ShadowSystemClock.advanceBy(age)
            registrar.activeListeners.single().onLocationChanged(location)
            return collected.single()
        } finally {
            seamFeed.stopUpdates()
            collectJob.cancel()
        }
    }

    /** The phone's Location switch, which takes every provider with it. */
    private fun switchLocation(on: Boolean) {
        shadowLocationManager.setLocationEnabled(on)
        shadowLocationManager.setProviderEnabled(LocationManager.GPS_PROVIDER, on)
        shadowLocationManager.setProviderEnabled(LocationManager.FUSED_PROVIDER, on)
        ShadowLooper.idleMainLooper()
    }

    private fun locationAt(lat: Double, lon: Double, timeMillis: Long): Location =
        Location(LocationManager.GPS_PROVIDER).apply {
            latitude = lat
            longitude = lon
            time = timeMillis
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
            accuracy = 4f
            altitude = 540.0
            speed = 0f
        }

    private fun feedOver(registrar: LocationUpdateRegistrar) = AndroidLocationFeed(
        context = context,
        clock = clock,
        keptOnPhone = keptOnPhone,
        heights = seaLevelHeights(),
        registrar = registrar,
        permissionReader = { LocationPermissionStatus.GRANTED_FINE }
    )

    private data class RecordedRequest(val provider: String, val request: LocationRequest)

    private class FakeLocationUpdateRegistrar(
        var provider: String?,
        var isEnabled: Boolean = true,
        var requestFailure: (() -> Throwable?)? = null
    ) : LocationUpdateRegistrar {
        var onRequested: () -> Unit = {}
        val activeListeners = mutableListOf<LocationListener>()
        val removedListeners = mutableListOf<LocationListener>()
        val requests = mutableListOf<RecordedRequest>()

        override fun resolveProvider(): ResolvedLocationProvider? =
            provider?.let { ResolvedLocationProvider(name = it, isEnabled = isEnabled) }

        override fun requestUpdates(provider: String, request: LocationRequest, listener: LocationListener) {
            requestFailure?.invoke()?.let { throw it }
            requests += RecordedRequest(provider = provider, request = request)
            activeListeners += listener
            onRequested()
        }

        override fun removeUpdates(listener: LocationListener) {
            if (activeListeners.remove(listener)) {
                removedListeners += listener
            }
        }
    }
}
