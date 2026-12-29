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
internal class OpenHikeRequest(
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
    private var landed: OpenHikeRequest? = null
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
        if (opened != null && opensArrival()) {
            landed = request
            selectTrail(opened, HikeDetailRoute(request.hikeId))
            bindArrival(opened)
        }
        pending = null
        if (awaitingNavigation) foreground()
    }

    /** Nav3 restores the deepest detail (or Home). Watch from there without replaying the tap. */
    fun bindArrival(shell: ShellNavControllers) {
        val request = landed?.takeIf { opensArrival(it) } ?: return
        fun deepestDetail() = shell.backStack.lastOrNull { it is HikeDetailRoute } as? HikeDetailRoute

        // Back can beat both the next frame and the service reply even if the detail already
        // published its trail. Follow changes synchronously for this arrival alone.
        shell.navigator.onStackChanged = object : () -> Unit {
            private var route = deepestDetail()

            override fun invoke() {
                if (shell.navigator.onStackChanged !== this) return
                if (!opensArrival(request)) {
                    shell.navigator.onStackChanged = null
                    return
                }
                val next = deepestDetail()
                if (next != route) {
                    route = next
                    // Home releases the detail, but a new choice there can still beat the reply.
                    if (next == null) claims.syncBackStack(shell.backStack.toList()) else selectTrail(shell, next)
                }
            }
        }
    }

    private fun selectTrail(shell: ShellNavControllers, route: HikeDetailRoute) {
        val hikeId = route.hikeId
        val loading = TrailFollowClaim(
            publishIfPresent = {
                walks.selectForegroundHike(hikeId)
                true
            },
            release = { walks.detachForegroundHike(hikeId) }
        )
        claims.openTrail(
            shell.backStack.toList(),
            MapClaim(route, shell.backStack.lastIndexOf(route), selectedHikeId = hikeId, trailFollow = loading)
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
        pending?.takeIf { opensArrival(it) }?.let {
            state.putString(HIKE, it.hikeId.value)
            state.putString(ARRIVAL, it.arrivalId)
        }
        landed?.takeIf { opensArrival(it) }?.let {
            state.putString(LANDED_HIKE, it.hikeId.value)
            state.putString(LANDED_ARRIVAL, it.arrivalId)
        }
    }

    fun restoreFrom(state: Bundle) {
        state.getString(HIKE)?.let { request(HikeId(it), state.getString(ARRIVAL)) }
        state.getString(LANDED_HIKE)?.let {
            landed = OpenHikeRequest(HikeId(it), state.getString(LANDED_ARRIVAL), this)
        }
    }

    private companion object {
        const val LANDED_HIKE = "arrival.landedHike"
        const val LANDED_ARRIVAL = "arrival.landedId"
        const val HIKE = "arrival.pendingHike"
        const val ARRIVAL = "arrival.pendingId"
    }
}
