package app.openhikes.core.location

import android.Manifest
import android.app.Application
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationManager
import android.location.LocationRequest
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikerPosition
import app.openhikes.core.model.UserSettings
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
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
import org.robolectric.shadows.SensorBuilder
import org.robolectric.shadows.SensorEventBuilder
import org.robolectric.shadows.ShadowLocationManager
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowSensorManager
import org.robolectric.shadows.ShadowSystemClock

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidHikerPositionFeedTest {
    private lateinit var shadowLocationManager: ShadowLocationManager
    private lateinit var shadowSensorManager: ShadowSensorManager
    private lateinit var permissionFeed: LocalFakeLocationFeed
    private lateinit var feed: AndroidHikerPositionFeed
    private val clock = object : OpenHikesClock {
        override fun now(): Instant = Instant.parse("2026-08-14T09:00:00Z")

        override fun monotonicMillis(): Long = SystemClock.elapsedRealtime()
    }

    /** Its background scope is the privacy gate's, and ends with the test. */
    private val testScope = TestScope(UnconfinedTestDispatcher())

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        shadowLocationManager = Shadows.shadowOf(app.getSystemService(LocationManager::class.java))
        shadowLocationManager.setProviderEnabled(LocationManager.FUSED_PROVIDER, true)
        shadowSensorManager = Shadows.shadowOf(app.getSystemService(SensorManager::class.java))
        permissionFeed = LocalFakeLocationFeed()
        feed = AndroidHikerPositionFeed(app, permissionFeed, nothingKeptOnPhone(clock, testScope.backgroundScope))
    }

    @Test
    fun deniedAccessShowsNoDotAndNeverListensForLocation() = testScope.runTest {
        permissionFeed.setPermission(LocationPermissionStatus.DENIED)
        val (collected, job) = collectPositions()

        ShadowLooper.idleMainLooper()

        assertThat(collected).containsExactly(null)
        assertThat(activeLocationRequestCount()).isEqualTo(0)
        job.cancel()
    }

    @Test
    fun fusedFixesBecomePositionsAndListeningStopsWhenTheMapStopsCollecting() = testScope.runTest {
        val (collected, job) = collectPositions()

        shadowLocationManager.simulateLocation(locationAt(LocationManager.FUSED_PROVIDER, accuracyMeters = 6f))
        ShadowLooper.idleMainLooper()

        // Precise access must ask for high accuracy, or the fused provider never turns GNSS on.
        val request = shadowLocationManager.getLocationRequests(LocationManager.FUSED_PROVIDER).single()
        assertThat(request.quality).isEqualTo(LocationRequest.QUALITY_HIGH_ACCURACY)
        assertThat(collected.last()).isEqualTo(
            HikerPosition(coordinate = THUMSEE, accuracyMeters = 6.0, headingDegrees = null)
        )

        job.cancel()
        assertThat(activeLocationRequestCount()).isEqualTo(0)
    }

    @Test
    fun lastKnownLocationShowsTheDotBeforeTheFirstLiveFix() = testScope.runTest {
        shadowLocationManager.simulateLocation(locationAt(LocationManager.FUSED_PROVIDER, accuracyMeters = 30f))
        val (collected, job) = collectPositions()

        ShadowLooper.idleMainLooper()

        assertThat(collected.last()?.coordinate).isEqualTo(THUMSEE)
        assertThat(collected.last()?.accuracyMeters).isEqualTo(30.0)
        job.cancel()
    }

    /** The map follows the dot, and fetches what it shows there. */
    @Test
    fun aFixTheArrivalCheckGotIsNotShownAndTheNextOneIs() = testScope.runTest {
        val settings = LocalFakeUserSettingsRepository(UserSettings(backgroundTrailTrackingEnabled = true))
        val keptOnPhone = LocationsKeptOnPhone(settings, clock, backgroundScope)
        feed = AndroidHikerPositionFeed(ApplicationProvider.getApplicationContext(), permissionFeed, keptOnPhone)
        shadowLocationManager.simulateLocation(locationAt(LocationManager.FUSED_PROVIDER, accuracyMeters = 30f))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        keptOnPhone.onAppForegrounded()
        val (collected, job) = collectPositions()
        ShadowLooper.idleMainLooper()
        assertThat(collected).containsExactly(null)

        ShadowSystemClock.advanceBy(Duration.ofSeconds(3))
        shadowLocationManager.simulateLocation(locationAt(LocationManager.FUSED_PROVIDER, accuracyMeters = 6f))
        ShadowLooper.idleMainLooper()
        assertThat(collected.last()?.accuracyMeters).isEqualTo(6.0)
        job.cancel()
    }

    @Test
    fun anHoursOldCachedFixIsNotShownAsTheHikersPosition() = testScope.runTest {
        shadowLocationManager.simulateLocation(locationAt(LocationManager.FUSED_PROVIDER, accuracyMeters = 6f))
        ShadowSystemClock.advanceBy(Duration.ofHours(2))
        val (collected, job) = collectPositions()

        ShadowLooper.idleMainLooper()
        assertThat(collected).containsExactly(null)

        shadowLocationManager.simulateLocation(locationAt(LocationManager.FUSED_PROVIDER, accuracyMeters = 6f))
        ShadowLooper.idleMainLooper()
        assertThat(collected.last()?.coordinate).isEqualTo(THUMSEE)
        job.cancel()
    }

    @Test
    fun aCachedFixFromHalfAMinuteAgoStillShowsTheDot() = testScope.runTest {
        shadowLocationManager.simulateLocation(locationAt(LocationManager.FUSED_PROVIDER, accuracyMeters = 12f))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(30))
        val (collected, job) = collectPositions()

        ShadowLooper.idleMainLooper()

        assertThat(collected.last()?.accuracyMeters).isEqualTo(12.0)
        job.cancel()
    }

    @Test
    fun approximateAccessStillShowsTheHikerThroughTheNetworkProvider() = testScope.runTest {
        permissionFeed.setPermission(LocationPermissionStatus.GRANTED_COARSE)
        shadowLocationManager.setProviderEnabled(LocationManager.NETWORK_PROVIDER, true)
        val (collected, job) = collectPositions()

        shadowLocationManager.simulateLocation(locationAt(LocationManager.FUSED_PROVIDER, accuracyMeters = 1_500f))
        ShadowLooper.idleMainLooper()

        assertThat(shadowLocationManager.getLocationRequests(LocationManager.GPS_PROVIDER)).isEmpty()
        assertThat(shadowLocationManager.getLocationRequests(LocationManager.FUSED_PROVIDER).single().quality)
            .isEqualTo(LocationRequest.QUALITY_BALANCED_POWER_ACCURACY)
        assertThat(collected.last()?.accuracyMeters).isEqualTo(1_500.0)
        job.cancel()
    }

    @Test
    fun compassHeadingIsCorrectedFromMagneticToTrueNorth() = testScope.runTest {
        val sensor = SensorBuilder.newBuilder().setType(Sensor.TYPE_ROTATION_VECTOR).build()
        shadowSensorManager.addSensor(sensor)
        val (collected, job) = collectPositions()
        val fix = locationAt(LocationManager.FUSED_PROVIDER, accuracyMeters = 6f)
        shadowLocationManager.simulateLocation(fix)

        shadowSensorManager.sendSensorEventToListeners(
            SensorEventBuilder.newBuilder(sensor, flatDeviceFacing(magneticAzimuthDegrees = 90.0)).build()
        )
        ShadowLooper.idleMainLooper()

        val declination = GeomagneticField(
            fix.latitude.toFloat(),
            fix.longitude.toFloat(),
            fix.altitude.toFloat(),
            fix.time
        ).declination.toDouble()
        assertThat(collected.last()?.headingDegrees).isWithin(HEADING_TOLERANCE_DEGREES).of(90.0 + declination)

        job.cancel()
        assertThat(shadowSensorManager.listeners).isEmpty()
    }

    @Test
    fun compassJitterBelowThreeDegreesDoesNotRedrawTheDot() = testScope.runTest {
        val sensor = SensorBuilder.newBuilder().setType(Sensor.TYPE_ROTATION_VECTOR).build()
        shadowSensorManager.addSensor(sensor)
        val (collected, job) = collectPositions()
        shadowLocationManager.simulateLocation(locationAt(LocationManager.FUSED_PROVIDER, accuracyMeters = 6f))
        shadowSensorManager.sendSensorEventToListeners(
            SensorEventBuilder.newBuilder(sensor, flatDeviceFacing(magneticAzimuthDegrees = 90.0)).build()
        )
        ShadowLooper.idleMainLooper()
        val emissionsAfterFirstHeading = collected.size

        shadowSensorManager.sendSensorEventToListeners(
            SensorEventBuilder.newBuilder(sensor, flatDeviceFacing(magneticAzimuthDegrees = 91.5)).build()
        )
        ShadowLooper.idleMainLooper()
        assertThat(collected).hasSize(emissionsAfterFirstHeading)

        shadowSensorManager.sendSensorEventToListeners(
            SensorEventBuilder.newBuilder(sensor, flatDeviceFacing(magneticAzimuthDegrees = 100.0)).build()
        )
        ShadowLooper.idleMainLooper()
        assertThat(collected.size).isGreaterThan(emissionsAfterFirstHeading)
        job.cancel()
    }

    @Test
    fun withoutACompassATrustedWalkingCourseBecomesTheHeading() = testScope.runTest {
        val (collected, job) = collectPositions()

        shadowLocationManager.simulateLocation(
            locationAt(LocationManager.FUSED_PROVIDER, accuracyMeters = 6f).apply {
                speed = 1.3f
                bearing = 200f
                bearingAccuracyDegrees = 10f
            }
        )
        ShadowLooper.idleMainLooper()
        assertThat(collected.last()?.headingDegrees).isEqualTo(200.0)

        ShadowSystemClock.advanceBy(Duration.ofSeconds(3))
        shadowLocationManager.simulateLocation(
            locationAt(LocationManager.FUSED_PROVIDER, accuracyMeters = 6f).apply {
                speed = 0.1f
                bearing = 200f
            }
        )
        ShadowLooper.idleMainLooper()
        assertThat(collected.last()?.headingDegrees).isNull()
        job.cancel()
    }

    private fun activeLocationRequestCount(): Int = listOf(
        LocationManager.FUSED_PROVIDER,
        LocationManager.GPS_PROVIDER,
        LocationManager.NETWORK_PROVIDER
    ).sumOf { provider -> shadowLocationManager.getLocationRequests(provider).size }

    private fun TestScope.collectPositions(): Pair<List<HikerPosition?>, Job> {
        val collected = mutableListOf<HikerPosition?>()
        val job = feed.position
            .onEach { collected.add(it) }
            .launchIn(CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        return collected to job
    }

    /**
     * Rotation vector of a phone lying flat with its top edge turned [magneticAzimuthDegrees]
     * clockwise from magnetic north.
     */
    private fun flatDeviceFacing(magneticAzimuthDegrees: Double): FloatArray {
        val halfAngle = Math.toRadians(-magneticAzimuthDegrees) / 2.0
        return floatArrayOf(0f, 0f, sin(halfAngle).toFloat(), cos(halfAngle).toFloat())
    }

    private fun locationAt(provider: String, accuracyMeters: Float): Location = Location(provider).apply {
        latitude = THUMSEE.latitude
        longitude = THUMSEE.longitude
        time = FIX_TIME_MILLIS
        elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        accuracy = accuracyMeters
        altitude = 540.0
    }

    private companion object {
        val THUMSEE = GeoCoordinate(latitude = 47.71842, longitude = 12.83177)
        const val FIX_TIME_MILLIS = 1_780_000_000_000L
        const val HEADING_TOLERANCE_DEGREES = 0.5
    }
}
