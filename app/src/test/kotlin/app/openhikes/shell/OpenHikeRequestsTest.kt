package app.openhikes.shell

import android.os.Bundle
import app.openhikes.core.location.ArrivingTrail
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailFollowClaim
import app.openhikes.core.model.HikeId
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.ui.navigation.HikeDetailRoute
import app.openhikes.core.ui.navigation.MapHomeRoute
import app.openhikes.core.ui.navigation.MapModesRoute
import app.openhikes.core.ui.navigation.TrailMakerRoute
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OpenHikeRequestsTest {
    private val a = HikeId("a")
    private val b = HikeId("b")
    private val arrival = ArrivingTrail(a, "Meadow", "current")
    private val fake = FakeTrailWalkController(TrailWalkSessionState(arrivingTrail = arrival))
    private val events = mutableListOf<String>()
    private val walks = object : TrailWalkController by fake {
        override fun selectForegroundHike(hikeId: HikeId) {
            events += hikeId.value
        }

        override fun detachForegroundHike(hikeId: HikeId) {
            events += "release ${hikeId.value}"
        }

        override fun onAppForegrounded() {
            events += "foreground"
        }
    }
    private val claims = MapClaimCoordinator()
    private val requests = OpenHikeRequests(walks, claims)
    private val shell = shellControllersOn(MapHomeRoute, HikeDetailRoute(b))

    private fun tap() {
        requests.onStart()
        requests.request(a, arrival.arrivalId)
        requests.onResume()
        checkNotNull(requests.pending).land(shell) {}
    }

    @Test
    fun backBeforeTheFirstFrameRestoresThePreviousTrailEvenAfterAnOverlay() {
        val retained = TrailFollowClaim(
            publishIfPresent = {
                events += "attach b"
                true
            },
            release = { events += "release b" }
        )
        claims.registerClaim(MapClaim(HikeDetailRoute(b), 1, trailFollow = retained))
        events.clear()
        tap()
        shell.navigator.navigate(MapModesRoute)
        shell.navigator.pop()
        claims.refreshTrail(retained)
        assertThat(events).containsExactly("a", "foreground").inOrder()
        shell.navigator.pop()
        assertThat(events.last()).isEqualTo("attach b")
        assertThat(claims.activeClaim.value?.routeKey).isEqualTo(HikeDetailRoute(b))
    }

    @Test
    fun aMissingRowReleasesTheSelectionBeforeItsScreenCloses() {
        tap()
        val missing = TrailFollowClaim({ false }, { events += "missing" })
        claims.registerClaim(MapClaim(HikeDetailRoute(a), 2, trailFollow = missing))
        assertThat(events).containsExactly("a", "foreground", "release a").inOrder()
    }

    @Test
    fun aNewChoiceAndDeletionTakeEffectBeforeEitherDetailIsCreated() {
        tap()
        val other = HikeId("c")
        shell.navigator.navigate(HikeDetailRoute(other))
        assertThat(events.last()).isEqualTo("c")
        shell.navigator.removeRoutesForHike(other)
        assertThat(events.last()).isEqualTo("a")
        shell.navigator.removeRoutesMatching { it is HikeDetailRoute }
        assertThat(events.last()).isEqualTo("release a")
        assertThat(claims.activeClaim.value).isNull()
    }

    @Test
    fun aRecreationKeepsOnlyTheUnansweredTapAndTheNextResumeIsOrdinary() {
        requests.request(a, arrival.arrivalId)
        requests.onStart()
        requests.onResume()
        requests.onStop(recreating = true)
        val state = Bundle().also(requests::saveTo)
        val restored = OpenHikeRequests(walks, MapClaimCoordinator())
        restored.restoreFrom(state)
        restored.onStart()
        restored.onResume()
        assertThat(events).isEmpty()
        checkNotNull(restored.pending).land(shell) {}
        assertThat(events).containsExactly("a", "foreground").inOrder()
        assertThat(Bundle().also(restored::saveTo).isEmpty).isTrue()
        restored.onStop(recreating = false)
        restored.onStart()
        restored.onResume()
        assertThat(events).containsExactly("a", "foreground", "foreground").inOrder()
    }

    @Test
    fun returningToAFormDoesNotSelectTheTrailUnderIt() {
        val form = shellControllersOn(MapHomeRoute, HikeDetailRoute(a), HikeDetailRoute(b), TrailMakerRoute)
        requests.onStart()
        requests.request(a, arrival.arrivalId)
        requests.onResume()
        checkNotNull(requests.pending).land(form) {}
        assertThat(form.navigator.backRequestedOn).isEqualTo(TrailMakerRoute)
        form.navigator.onBackRequestTaken(TrailMakerRoute)
        assertThat(events).containsExactly("foreground")
        assertThat(requests.pending).isNull()
    }

    @Test
    fun aNewChoiceInvalidatesEvenAnAlreadyDispatchedEffect() {
        requests.onStart()
        requests.request(a, arrival.arrivalId)
        requests.onResume()
        val previous = checkNotNull(requests.pending)
        requests.request(b)
        previous.land(shell) {}
        assertThat(shell.navigator.currentRoute).isEqualTo(HikeDetailRoute(b))
        assertThat(events).containsExactly("foreground")
    }

    @Test
    fun anEarlierNotificationCannotClaimTheNextArrivalOnTheSameTrail() {
        requests.onStart()
        requests.request(a, arrival.arrivalId)
        requests.onResume()
        fake.setSession(TrailWalkSessionState(arrivingTrail = arrival.copy(arrivalId = "new")))
        checkNotNull(requests.pending).land(shell) {}
        assertThat(events).containsExactly("foreground")
    }
}
