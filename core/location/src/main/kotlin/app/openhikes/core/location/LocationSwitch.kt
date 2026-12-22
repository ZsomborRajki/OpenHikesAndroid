package app.openhikes.core.location

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import androidx.core.content.ContextCompat
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.model.LocationFix
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What [AndroidLocationFeed] knows of the phone's Location switch, and what each fix has to say of
 * it: every time Location went off is on the fixes that follow
 * ([LocationFix.locationOffAtElapsedMillis]), however soon it was back, because no fix came
 * meanwhile. A switch turned back within a fraction of a second, before Android stopped its
 * providers, is none: the fixes went on. Its caller holds the feed's lock.
 */
internal class LocationSwitch(private val clock: OpenHikesClock) {
    private val offState = MutableStateFlow(false)
    private val offAtState = MutableStateFlow<Long?>(null)
    private var previousOffAtMillis: Long? = null
    private var hasFixSinceOff = true
    private var lastFixTakenAtMillis: Long? = null

    val isOff: StateFlow<Boolean> = offState.asStateFlow()
    val offAtElapsedMillis: StateFlow<Long?> = offAtState.asStateFlow()

    /** The switch stands at [isOff] now; it also [wentOff] when it was off for a moment before that. */
    fun stands(isOff: Boolean, wentOff: Boolean = isOff) {
        // Off again before a fix came is one stretch without any, from when it began.
        if (wentOff && !offState.value && hasFixSinceOff) {
            previousOffAtMillis = offAtState.value
            offAtState.value = clock.monotonicMillis()
            hasFixSinceOff = false
        }
        offState.value = isOff
    }

    /** Updates ended, so the switch is nobody's business. */
    fun isNotWatched() {
        offState.value = false
    }

    /**
     * [fix] with the last time Location went off before it. A new fix is proof that Location is on,
     * whatever Android has said of it. One no newer than the last before the outage is not: it is
     * from before it.
     */
    fun marked(fix: LocationFix): LocationFix {
        val isNew = lastFixTakenAtMillis?.let { fix.takenAtMillis > it } ?: true
        if (isNew) {
            lastFixTakenAtMillis = fix.takenAtMillis
            hasFixSinceOff = true
            offState.value = false
        }
        val offAt = if (hasFixSinceOff) offAtState.value else previousOffAtMillis
        return fix.copy(locationOffAtElapsedMillis = offAt)
    }
}

/**
 * Android's broadcasts that Location was switched, or a provider with it: a second word of what the
 * location listener is told, which says nothing of a switch turned just before it was registered,
 * or of a provider other than its own.
 */
internal class LocationSwitchReceiver(private val context: Context, private val onSwitched: () -> Unit) {
    private var isRegistered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            onSwitched()
        }
    }

    fun start() {
        if (isRegistered) return
        val filter = IntentFilter(LocationManager.MODE_CHANGED_ACTION).apply {
            addAction(LocationManager.PROVIDERS_CHANGED_ACTION)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        isRegistered = true
    }

    fun stop() {
        if (!isRegistered) return
        isRegistered = false
        runCatching { context.unregisterReceiver(receiver) }
    }
}
