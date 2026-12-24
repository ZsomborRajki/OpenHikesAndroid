package app.openhikes.core.location

import android.location.Location
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.model.UserSettings
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * Which locations may not leave the phone, because *Background Trail Tracking* may have checked
 * them: before it is turned on, OpenHikes promises that the locations it checks are never sent
 * anywhere.
 *
 * ## Why by time
 *
 * Android remembers one last location per provider, whoever asked for it, so what the app finds as
 * it opens can be what Android got for [TrailArrivalReceiver] a moment or hours before. A location
 * does not say what it was got for, only when it was measured. So with the switch on, a location
 * counts as checked unless it was measured since the hiker opened OpenHikes: from then on the app
 * asks for locations itself, for the map and the forecast. That is also the only reading that holds
 * for a delivery still on its way, or one an ended process was given.
 *
 * The check goes on while the app is open, and Android may hand it a location the app asked for then:
 * one the map and the forecast use, that the check only sees as well. Those are not held back.
 *
 * ## Once the switch is off
 *
 * The promise is about the location, not about the switch, and the last location the check got stays
 * the phone's last known one until something measures another. So one measured before the switch went
 * off is still held back, also in a later process ([UserSettings.backgroundTrailTrackingOffAt]).
 * Whatever is measured afterwards is free, as is everything on a phone where the switch was never on.
 * A restart of the phone ends it, since Android forgets the last location with it.
 *
 * ## Who asks
 *
 * [LocationFeed]'s one-shot lookups and [HikerPositionFeed], where the forecast, the map, and Trail
 * Maker get the hiker's position. [LocationFeed.fixes] are not asked about: they come only while a
 * hike is recorded or a trail followed, and [HikeWeatherSync] keeps back those of a walk that began
 * with the app closed.
 */
@Singleton
class LocationsKeptOnPhone @Inject constructor(
    userSettingsRepository: UserSettingsRepository,
    private val clock: OpenHikesClock,
    @ApplicationScope applicationScope: CoroutineScope
) {
    /** `null` until the hiker's settings are read. */
    private val tracking: StateFlow<Tracking?> = userSettingsRepository.userSettings
        .map(::trackingOf)
        .stateIn(applicationScope, SharingStarted.Eagerly, initialValue = null)

    /** When OpenHikes came on screen, in elapsed realtime; `null` while it is not. */
    @Volatile
    private var openedAtMillis: Long? = null

    fun onAppForegrounded() {
        if (openedAtMillis == null) openedAtMillis = clock.monotonicMillis()
    }

    /** Not for a screen Android is only rebuilding: the app stays open through a rotation. */
    fun onAppBackgrounded() {
        openedAtMillis = null
    }

    /** Waits until the hiker's settings are read: until then every location is kept on the phone. */
    suspend fun awaitSettings() {
        tracking.filterNotNull().first()
    }

    /** Whether [location] has to stay on the phone. */
    fun keeps(location: Location): Boolean {
        val tracking = tracking.value
        val freeFromMillis = when {
            tracking == null -> null
            tracking.isOn -> openedAtMillis
            else -> tracking.offAtMillis
        }
        return freeFromMillis == null || location.elapsedRealtimeMillis < freeFromMillis
    }

    private fun trackingOf(settings: UserSettings): Tracking {
        val offAt = settings.backgroundTrailTrackingOffAt?.takeIf {
            it.bootCount == clock.bootCount() && it.elapsedRealtimeMillis <= clock.monotonicMillis()
        }
        return Tracking(
            isOn = settings.backgroundTrailTrackingEnabled,
            offAtMillis = offAt?.elapsedRealtimeMillis ?: 0L
        )
    }

    /** @property offAtMillis when the switch last went off since the phone started, or zero. */
    private data class Tracking(val isOn: Boolean, val offAtMillis: Long)
}
