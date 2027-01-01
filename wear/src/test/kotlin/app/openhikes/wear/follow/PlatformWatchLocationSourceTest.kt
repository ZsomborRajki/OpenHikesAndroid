package app.openhikes.wear.follow

import android.Manifest
import android.app.Application
import android.location.Location
import android.location.LocationManager
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.ReceiveTurbine
import app.cash.turbine.test
import app.openhikes.core.common.HikeClock
import app.openhikes.core.model.LocationFix
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.seaLevelHeights
import com.google.common.truth.Truth.assertThat
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * [PlatformWatchLocationSource] against the platform's own rules for a provider that is off: it takes
 * the request, tells the listener that the provider is off, and never delivers a fix.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class PlatformWatchLocationSourceTest {
    private val application: Application = ApplicationProvider.getApplicationContext()
    private val watch = shadowOf(application.getSystemService(LocationManager::class.java))
    private val clock = TestClock()
    private val source = PlatformWatchLocationSource(application, HikeClock(clock), seaLevelHeights())

    @Before
    fun aWatchWithBothProvidersAndLocationAllowed() {
        shadowOf(application).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        PROVIDERS.forEach { watch.setProviderEnabled(it, true) }
    }

    /** Location's switch and, as the platform does with it, every provider, each telling its listeners. */
    private fun switchLocationOff() {
        watch.setLocationEnabled(false)
        PROVIDERS.forEach { watch.setProviderEnabled(it, false) }
    }

    private fun fix(provider: String, latitude: Double) = watch.simulateLocation(
        Location(provider).apply {
            this.latitude = latitude
            longitude = 19.0
            accuracy = 5f
            time = clock.nowEpochMillis()
            elapsedRealtimeNanos = clock.monotonicMillis() * 1_000_000L
        }
    )

    /** Waits, for the fixes come on a thread of the source's own, until [provider] is asked for them. */
    private suspend fun ReceiveTurbine<LocationFix>.assertDelivers(provider: String, latitude: Double) {
        fix(provider, latitude)
        assertThat(awaitItem().latitude).isEqualTo(latitude)
    }

    @Test
    fun withLocationOffTheFixesEndAtOnceRatherThanNeverCome() = runBlocking {
        watch.setLocationEnabled(false)

        assertThat(source.isLocationOn()).isFalse()
        source.fixes().test { awaitComplete() }
    }

    @Test
    fun aProviderThatIsOffIsPassedOverForOneThatIsOn() = runBlocking {
        watch.setProviderEnabled(LocationManager.FUSED_PROVIDER, false)

        source.fixes().test {
            assertDelivers(LocationManager.GPS_PROVIDER, latitude = 47.0)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun withEveryProviderOffTheFixesEndThoughLocationIsOn() = runBlocking {
        PROVIDERS.forEach { watch.setProviderEnabled(it, false) }

        assertThat(source.isLocationOn()).isTrue()
        source.fixes().test { awaitComplete() }
    }

    @Test
    fun locationSwitchedOffAfterAFixEndsTheFixesAndNothingStaysRegistered() = runBlocking {
        source.fixes().test {
            assertDelivers(LocationManager.FUSED_PROVIDER, latitude = 47.0)

            switchLocationOff()

            awaitComplete()
        }
        PROVIDERS.forEach { assertThat(watch.getLocationRequests(it)).isEmpty() }
    }

    @Test
    fun aFusedProviderThatGoesWhileLocationStaysOnLeavesTheWalkToTheWatchsGps() = runBlocking {
        source.fixes().test {
            assertDelivers(LocationManager.FUSED_PROVIDER, latitude = 47.0)

            // As when Play services, which runs it, is updated in the middle of a hike.
            watch.setProviderEnabled(LocationManager.FUSED_PROVIDER, false)
            withTimeout(5.seconds) {
                while (watch.getLocationRequests(LocationManager.GPS_PROVIDER).isEmpty()) yield()
            }

            assertDelivers(LocationManager.GPS_PROVIDER, latitude = 47.1)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aQuietProviderThatIsOnIsNotTakenForLocationOff() = runBlocking {
        source.fixes().test {
            expectNoEvents()
            assertThat(source.isLocationOn()).isTrue()
            // Still listening: the first fix, however late, is delivered.
            assertDelivers(LocationManager.FUSED_PROVIDER, latitude = 47.0)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun theWatchsLocationIsFollowedAsItGoesOffAndOn() = runBlocking {
        source.locationOn().test {
            assertThat(awaitItem()).isTrue()

            watch.setLocationEnabled(false)
            shadowOf(application.mainLooper).idle()
            assertThat(awaitItem()).isFalse()

            watch.setLocationEnabled(true)
            shadowOf(application.mainLooper).idle()
            assertThat(awaitItem()).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }

    private companion object {
        val PROVIDERS = listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER)
    }
}
