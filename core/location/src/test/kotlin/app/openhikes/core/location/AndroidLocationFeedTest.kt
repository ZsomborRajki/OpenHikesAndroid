package app.openhikes.core.location

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingEnergyPolicy
import app.openhikes.core.model.RecordingEnergyProfile
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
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

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        context = app
        val manager = context.getSystemService(LocationManager::class.java)
        shadowLocationManager = Shadows.shadowOf(manager)
        shadowLocationManager.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        feed = AndroidLocationFeed(context)
    }

    @Test
    fun activeProfilesDeliverTimedStationarySamplesWhileAutoPausedAppliesDistanceFilter() = runTest {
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
    fun presentButDisabledProvidersAreUnavailableWhileAnEnabledOneRegistersAndWaitsForAFix() = runTest {
        shadowLocationManager.setProviderEnabled(LocationManager.GPS_PROVIDER, false)
        shadowLocationManager.setProviderEnabled(LocationManager.FUSED_PROVIDER, false)
        val collected = mutableListOf<LocationFix>()
        val collectJob = feed.fixes
            .onEach { collected.add(it) }
            .launchIn(CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        try {
            assertThat(feed.startUpdates(RecordingEnergyProfile.Precise))
                .isInstanceOf(LocationRegistrationResult.ProviderUnavailable::class.java)
            assertThat(feed.activeProfile.value).isNull()

            shadowLocationManager.setProviderEnabled(LocationManager.FUSED_PROVIDER, true)
            assertThat(feed.startUpdates(RecordingEnergyProfile.Precise))
                .isEqualTo(LocationRegistrationResult.Registered)
            assertThat(feed.activeProfile.value).isEqualTo(RecordingEnergyProfile.Precise)
            ShadowLooper.idleMainLooper()
            assertThat(collected).isEmpty()
        } finally {
            feed.stopUpdates()
            collectJob.cancel()
        }
    }

    @Test
    fun missingProviderReturnsUnavailableWithoutPublishingProfileOrGhostListener() {
        val registrar = FakeLocationUpdateRegistrar(provider = null)
        val seamFeed = AndroidLocationFeed(
            context = context,
            registrar = registrar,
            permissionReader = { LocationPermissionStatus.GRANTED_FINE }
        )

        val result = seamFeed.startUpdates(RecordingEnergyProfile.Precise)

        assertThat(result).isInstanceOf(LocationRegistrationResult.ProviderUnavailable::class.java)
        assertThat(seamFeed.activeProfile.value).isNull()
        assertThat(registrar.activeListeners).isEmpty()
    }

    @Test
    fun permissionRevokedAtRegistrationReturnsPermissionDeniedWithoutPublishingProfileOrGhostListener() {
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
            registrar = registrar,
            permissionReader = { permission }
        )

        val result = seamFeed.startUpdates(RecordingEnergyProfile.Precise)

        assertThat(result).isEqualTo(LocationRegistrationResult.PermissionDenied(LocationPermissionStatus.DENIED))
        assertThat(seamFeed.activeProfile.value).isNull()
        assertThat(registrar.activeListeners).isEmpty()
    }

    @Test
    fun providerDisappearingDuringProfileReplacementRemovesOldListenerAndClearsProfile() {
        val registrar = FakeLocationUpdateRegistrar(provider = LocationManager.GPS_PROVIDER)
        val seamFeed = AndroidLocationFeed(
            context = context,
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
    fun successfulRetryAfterFailureRegistersSingleListenerAndPreservesRequestParameters() = runTest {
        val registrar = FakeLocationUpdateRegistrar(provider = null)
        val seamFeed = AndroidLocationFeed(
            context = context,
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
            assertThat(pausedRequest.minUpdateDistanceMeters)
                .isEqualTo(autoPaused.distanceFilterMeters.toFloat())
        } finally {
            seamFeed.stopUpdates()
            collectJob.cancel()
        }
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

    private data class RecordedRequest(val provider: String, val request: LocationRequest)

    private class FakeLocationUpdateRegistrar(var provider: String?, var requestFailure: (() -> Throwable?)? = null) :
        LocationUpdateRegistrar {
        val activeListeners = mutableListOf<LocationListener>()
        val removedListeners = mutableListOf<LocationListener>()
        val requests = mutableListOf<RecordedRequest>()

        override fun resolveProvider(): String? = provider

        override fun requestUpdates(provider: String, request: LocationRequest, listener: LocationListener) {
            requestFailure?.invoke()?.let { throw it }
            requests += RecordedRequest(provider = provider, request = request)
            activeListeners += listener
        }

        override fun removeUpdates(listener: LocationListener) {
            if (activeListeners.remove(listener)) {
                removedListeners += listener
            }
        }
    }
}
