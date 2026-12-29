package app.openhikes.shell

import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.model.HikeId
import app.openhikes.core.ui.navigation.HikeDetailRoute

/** A single tap. A return held by a form has not opened the requested detail. */
class OpenHikeRequest internal constructor(
    internal val hikeId: HikeId,
    internal val arrivalId: String?,
    private val owner: OpenHikeRequests
) {
    internal fun land(controllers: ShellNavControllers, exitSearch: () -> Unit) {
        if (owner.pending !== this) return
        val route = HikeDetailRoute(hikeId)
        val changed = controllers.backStack.lastOrNull { it is HikeDetailRoute } != route
        controllers.returnToOrOpen(route, exitSearch)
        owner.finish(changed && controllers.navigator.currentRoute == route)
    }
}

/**
 * Android can deliver Near Trail between Start and Resume. While an arrival is already under
 * way, leave its service in charge until Resume and, for that exact notification, until the
 * shell has made its navigation decision. Never wait for a form, a profile or the next fix.
 */
internal class OpenHikeRequests(private val walks: TrailWalkController) {
    var pending by mutableStateOf<OpenHikeRequest?>(null)
        private set
    private var awaitingResume = false
    private var awaitingNavigation = false

    fun request(hikeId: HikeId, arrivalId: String? = null) {
        pending = OpenHikeRequest(hikeId, arrivalId, this)
        if (awaitingNavigation && !opensArrival()) foreground()
    }

    fun onStart() {
        awaitingResume = walks.sessionState.value.isConfirmingArrival
        if (!awaitingResume) foreground()
    }

    fun onResume() {
        if (!awaitingResume) return
        awaitingResume = false
        awaitingNavigation = opensArrival()
        if (!awaitingNavigation) foreground()
    }

    fun finish(opened: Boolean) {
        val request = pending ?: return
        if (opened && opensArrival()) walks.selectForegroundHike(request.hikeId)
        pending = null
        if (awaitingNavigation) foreground()
    }

    fun onStop(recreating: Boolean) {
        awaitingResume = false
        awaitingNavigation = false
        if (!recreating) cancelArrivalRequest()
    }

    fun cancelArrivalRequest() {
        if (pending?.arrivalId != null) finish(opened = false)
    }

    private fun foreground() {
        awaitingNavigation = false
        walks.onAppForegrounded()
    }

    private fun opensArrival(): Boolean {
        val arrival = walks.sessionState.value.arrivingTrail ?: return false
        return arrival.arrivalId.isNotBlank() &&
            pending?.hikeId == arrival.hikeId &&
            pending?.arrivalId == arrival.arrivalId
    }

    fun saveTo(state: Bundle) {
        val request = pending?.takeIf { opensArrival() } ?: return
        state.putString(HIKE, request.hikeId.value)
        state.putString(ARRIVAL, request.arrivalId)
    }

    fun restoreFrom(state: Bundle) {
        val hikeId = state.getString(HIKE) ?: return
        request(HikeId(hikeId), state.getString(ARRIVAL))
    }

    private companion object {
        const val HIKE = "arrival.pendingHike"
        const val ARRIVAL = "arrival.pendingId"
    }
}
