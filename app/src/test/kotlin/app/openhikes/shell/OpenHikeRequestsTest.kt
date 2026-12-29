package app.openhikes.shell

import android.os.Bundle
import app.openhikes.core.location.ArrivingTrail
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.model.HikeId
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.ui.navigation.HikeDetailRoute
import app.openhikes.core.ui.navigation.MapHomeRoute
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

        override fun onAppForegrounded() {
            events += "foreground"
        }
    }
    private val requests = OpenHikeRequests(walks)
    private val shell = shellControllersOn(MapHomeRoute, HikeDetailRoute(b))

    @Test
    fun aRecreationKeepsOnlyTheUnansweredTapAndTheNextResumeIsOrdinary() {
        requests.request(a, arrival.arrivalId)
        requests.onStart()
        requests.onResume()
        requests.onStop(recreating = true)
        val state = Bundle().also(requests::saveTo)
        val restored = OpenHikeRequests(walks)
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
