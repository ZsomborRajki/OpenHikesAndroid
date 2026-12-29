package app.openhikes.shell

import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailFollowClaim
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
        controllers.returnToOrOpen(route, exitSearch)
        owner.finish(controllers.takeIf { it.navigator.currentRoute == route })
    }
}

/**
 * Android can deliver Near Trail between Start and Resume. While an arrival is already under
 * way, leave its service in charge until Resume and, for that exact notification, until the
 * shell has made its navigation decision. Never wait for a form, a profile or the next fix.
 */
internal class OpenHikeRequests(private val walks: TrailWalkController, private val claims: MapClaimCoordinator) {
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

    fun finish(opened: ShellNavControllers?) {
        val request = pending ?: return
        if (opened != null && opensArrival()) select(opened, request)
        pending = null
        if (awaitingNavigation) foreground()
    }

    private fun select(shell: ShellNavControllers, request: OpenHikeRequest) {
        var route = HikeDetailRoute(request.hikeId)
        if (!reserve(shell, route, fromNotification = true)) return
        // Even a Back followed by a second navigation can precede the next frame. Only reserve
        // new details during this arrival. Later visits use the ordinary stack reconciliation.
        shell.navigator.onStackChanged = object : () -> Unit {
            override fun invoke() {
                if (shell.navigator.onStackChanged !== this) return
                if (!opensArrival(request)) {
                    shell.navigator.onStackChanged = null
                    return
                }
                val next = shell.backStack.lastOrNull { it is HikeDetailRoute } as? HikeDetailRoute
                if (next == null) {
                    shell.navigator.onStackChanged = null
                    claims.syncBackStack(shell.backStack.toList())
                } else if (next != route) {
                    route = next
                    reserve(shell, next, fromNotification = false)
                }
            }
        }
    }

    private fun reserve(shell: ShellNavControllers, route: HikeDetailRoute, fromNotification: Boolean): Boolean {
        val hikeId = route.hikeId
        val loading = TrailFollowClaim(
            publishIfPresent = {
                walks.selectForegroundHike(hikeId)
                true
            },
            release = { walks.detachForegroundHike(hikeId) },
            isReservation = true
        )
        return claims.openTrail(
            shell.backStack.toList(),
            MapClaim(route, shell.backStack.lastIndexOf(route), selectedHikeId = hikeId, trailFollow = loading),
            fromNotification = fromNotification
        )
    }

    fun onStop(recreating: Boolean) {
        awaitingResume = false
        awaitingNavigation = false
        if (!recreating) cancelArrivalRequest()
    }

    fun cancelArrivalRequest() {
        if (pending?.arrivalId != null) finish(opened = null)
    }

    private fun foreground() {
        awaitingNavigation = false
        walks.onAppForegrounded()
    }

    private fun opensArrival(request: OpenHikeRequest? = pending): Boolean {
        val arrival = walks.sessionState.value.arrivingTrail ?: return false
        return arrival.arrivalId.isNotBlank() &&
            request?.hikeId == arrival.hikeId &&
            request.arrivalId == arrival.arrivalId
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
