package app.openhikes.core.ui.navigation

import androidx.compose.runtime.mutableIntStateOf
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import app.openhikes.core.model.HikeId
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.Serializable
import org.junit.Test

class OpenHikesNavigatorTest {
    @Serializable
    private data class DummyHikeRoute(val hikeId: String) : OpenHikesRoute

    @Test
    fun navigateAvoidsConsecutiveDuplicatePushAndPopPreservesRoot() {
        val backStack = NavBackStack<NavKey>(MapHomeRoute)
        val navigator = OpenHikesNavigator(backStack)

        assertThat(navigator.canPop).isFalse()
        assertThat(navigator.pop()).isFalse()
        assertThat(navigator.currentRoute).isEqualTo(MapHomeRoute)

        navigator.navigate(SettingsRoute)
        navigator.navigate(SettingsRoute)
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, SettingsRoute).inOrder()
        assertThat(navigator.canPop).isTrue()

        assertThat(navigator.pop()).isTrue()
        assertThat(backStack.toList()).containsExactly(MapHomeRoute)
        assertThat(navigator.pop()).isFalse()

        navigator.replaceTop(RecordingRoute)
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, RecordingRoute).inOrder()
        navigator.replaceTop(DummyHikeRoute("h-99"))
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, DummyHikeRoute("h-99")).inOrder()
    }

    @Test
    fun replaceTopRevealsTheSameEntryImmediatelyBelowEvenAtTheRoot() {
        val saved = HikeDetailRoute(HikeId("saved"))
        val backStack = NavBackStack<NavKey>(MapHomeRoute, saved, SharedHikeRoute("link"))
        val navigator = OpenHikesNavigator(backStack)

        navigator.replaceTop(HikeDetailRoute(HikeId("saved")))
        assertThat(navigator.currentRoute).isSameInstanceAs(saved)
        assertThat(navigator.returnedTo).isNull()

        navigator.replaceTop(MapHomeRoute)
        assertThat(backStack.toList()).containsExactly(MapHomeRoute)
    }

    @Test
    fun removeRoutesMatchingStripsMatchingPushedEntriesAtomically() {
        val backStack = NavBackStack<NavKey>(
            MapHomeRoute,
            DummyHikeRoute("h-1"),
            SettingsRoute,
            DummyHikeRoute("h-1"),
            DummyHikeRoute("h-2")
        )
        val navigator = OpenHikesNavigator(backStack)

        navigator.removeRoutesMatching { route ->
            route is DummyHikeRoute && route.hikeId == "h-1"
        }

        assertThat(backStack.toList())
            .containsExactly(MapHomeRoute, SettingsRoute, DummyHikeRoute("h-2"))
            .inOrder()

        assertThat(navigator.pop()).isTrue()
        assertThat(navigator.pop()).isTrue()
        assertThat(backStack.toList()).containsExactly(MapHomeRoute)
    }

    @Test
    fun closeOntoMapClosesTheFullWindowScreenOnceAndRevealsTheMapEachTime() {
        val viewer = CommunityPhotoViewerRoute(ownerKey = "listing-1", startPhotoId = "p1")
        val backStack = NavBackStack<NavKey>(MapHomeRoute, CommunityTrailPreviewRoute("listing-1"), viewer)
        var reveals = 0
        val navigator = OpenHikesNavigator(backStack, onRevealMap = { reveals += 1 })

        navigator.closeOntoMap(viewer)
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, CommunityTrailPreviewRoute("listing-1")).inOrder()
        assertThat(reveals).isEqualTo(1)

        // Closed already, by a back gesture meanwhile: the screen beneath stays.
        navigator.closeOntoMap(viewer)
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, CommunityTrailPreviewRoute("listing-1")).inOrder()
        assertThat(reveals).isEqualTo(2)
    }

    @Test
    fun returnToGoesBackToTheOpenEntryAndPushesOnlyWhatIsNotOpen() {
        val trail = HikeDetailRoute(HikeId("h-1"))
        val backStack = NavBackStack<NavKey>(MapHomeRoute, trail, RecordingRoute, WeatherDetailRoute, MapModesRoute)
        val navigator = OpenHikesNavigator(backStack)

        navigator.returnTo(RecordingRoute)
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, trail, RecordingRoute).inOrder()

        // Already in front: nothing moves.
        navigator.returnTo(RecordingRoute)
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, trail, RecordingRoute).inOrder()

        // Another hike is another screen; the first is still the one returned to.
        val otherTrail = HikeDetailRoute(HikeId("h-2"))
        navigator.returnTo(otherTrail)
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, trail, RecordingRoute, otherTrail).inOrder()
        navigator.returnTo(trail)
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, trail).inOrder()
        assertThat(navigator.backRequestedOn).isNull()
    }

    @Test
    fun returnToHandsBackToAScreenThatMayAskInsteadOfClosingIt() {
        val backStack = NavBackStack<NavKey>(
            MapHomeRoute,
            RecordingRoute,
            SettingsRoute,
            TrailMakerRoute,
            MapModesRoute
        )
        val navigator = OpenHikesNavigator(backStack)

        navigator.returnTo(RecordingRoute)

        // The rest is closed, so leaving Trail Maker now or later leads to the recording.
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, RecordingRoute, TrailMakerRoute).inOrder()
        assertThat(navigator.backRequestedOn).isEqualTo(TrailMakerRoute)
        navigator.onBackRequestTaken(TrailMakerRoute)
        assertThat(navigator.backRequestedOn).isNull()

        // A screen opened over it withdraws a request it has not taken.
        navigator.returnTo(RecordingRoute)
        navigator.navigate(WeatherDetailRoute)
        assertThat(navigator.backRequestedOn).isNull()

        // Returned to itself, it is not asked to close.
        navigator.returnTo(TrailMakerRoute)
        assertThat(navigator.currentRoute).isEqualTo(TrailMakerRoute)
        assertThat(navigator.backRequestedOn).isNull()
    }

    @Test
    fun returnToLeavesOneEntryForAScreenThatWasOpenTwice() {
        val trail = HikeDetailRoute(HikeId("h-1"))
        val edit = RouteEditRoute(HikeId("h-1"))
        // A shared hike's link opens over whatever is open, and its saved copy takes its place.
        val backStack = NavBackStack<NavKey>(MapHomeRoute, trail, edit, SharedHikeRoute("link"))
        val navigator = OpenHikesNavigator(backStack)
        navigator.replaceTop(trail)

        navigator.returnTo(trail)
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, edit, trail).inOrder()
        assertThat(navigator.backRequestedOn).isNull()

        backStack.add(1, trail)
        backStack.add(WeatherDetailRoute)
        navigator.returnTo(trail)
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, edit, trail).inOrder()
    }

    @Test
    fun replaceOpensTheNextScreenWhereTheFinishedOneStands() {
        val saved = HikeDetailRoute(HikeId("saved"))
        val backStack = NavBackStack<NavKey>(MapHomeRoute, TrailMakerRoute)
        val navigator = OpenHikesNavigator(backStack)

        navigator.replace(TrailMakerRoute, saved)
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, saved).inOrder()

        // Closed already: there is no place to open anything in.
        navigator.replace(TrailMakerRoute, HikeDetailRoute(HikeId("late")))
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, saved).inOrder()
    }

    @Test
    fun replaceLeavesAScreenOpenedOverTheFinishedOneInFront() {
        val saved = HikeDetailRoute(HikeId("saved"))
        val backStack = NavBackStack<NavKey>(MapHomeRoute, TrailMakerRoute)
        val navigator = OpenHikesNavigator(backStack)
        navigator.returnTo(RecordingRoute)

        navigator.replace(TrailMakerRoute, saved)
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, saved, RecordingRoute).inOrder()

        // A widget asked for the saved hike itself, which is then open once.
        val asked = NavBackStack<NavKey>(MapHomeRoute, TrailMakerRoute, saved)
        OpenHikesNavigator(asked).replace(TrailMakerRoute, saved)
        assertThat(asked.toList()).containsExactly(MapHomeRoute, saved).inOrder()
    }

    @Test
    fun replaceGivesWayToARequestTheFinishedScreenHeldUp() {
        val backStack = NavBackStack<NavKey>(MapHomeRoute, RecordingRoute, TrailMakerRoute)
        val navigator = OpenHikesNavigator(backStack)
        navigator.returnTo(RecordingRoute)
        assertThat(navigator.backRequestedOn).isEqualTo(TrailMakerRoute)

        navigator.replace(TrailMakerRoute, HikeDetailRoute(HikeId("saved")))

        assertThat(backStack.toList()).containsExactly(MapHomeRoute, RecordingRoute).inOrder()
        assertThat(navigator.backRequestedOn).isNull()
    }

    @Test
    fun aRequestGoesOnThroughEveryScreenThatHeldIt() {
        val form = AddHikePlaceRoute(HikeId("h-1"), 47.7, 12.8)
        val placeRoute = HikePlaceDetailRoute(HikeId("h-1"), "place")
        val backStack = NavBackStack<NavKey>(MapHomeRoute, RecordingRoute, TrailMakerRoute, form)
        val returnDepth = mutableIntStateOf(0)
        OpenHikesNavigator(backStack, returnDepthState = returnDepth).returnTo(RecordingRoute)

        // The activity was recreated meanwhile: a new navigator over the stack and state saved with it.
        val navigator = OpenHikesNavigator(backStack, returnDepthState = returnDepth)
        assertThat(navigator.backRequestedOn).isEqualTo(form)

        // The save the form waited for would open the new place, but the request goes first.
        navigator.replaceTop(placeRoute)
        assertThat(navigator.backRequestedOn).isEqualTo(TrailMakerRoute)
        navigator.pop()
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, RecordingRoute).inOrder()
        assertThat(navigator.backRequestedOn).isNull()

        // It is over: a screen opened from here is left alone.
        navigator.navigate(form)
        assertThat(navigator.backRequestedOn).isNull()
        navigator.replaceTop(placeRoute)
        assertThat(navigator.currentRoute).isEqualTo(placeRoute)
    }

    @Test
    fun aScreenThatClosedForARequestDoesNotEndItForTheNextOne() {
        val form = AddHikePlaceRoute(HikeId("h-1"), 47.7, 12.8)
        val backStack = NavBackStack<NavKey>(MapHomeRoute, RecordingRoute, form, TrailMakerRoute)
        val navigator = OpenHikesNavigator(backStack)
        navigator.returnTo(RecordingRoute)

        navigator.pop()
        navigator.onBackRequestTaken(TrailMakerRoute)
        assertThat(navigator.backRequestedOn).isEqualTo(form)

        navigator.onBackRequestTaken(form)
        assertThat(navigator.backRequestedOn).isNull()
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, RecordingRoute, form).inOrder()
    }

    @Test
    fun aRequestKeepsToItsScreenWhenAFinishedOneBelowGivesWay() {
        val saved = HikeDetailRoute(HikeId("saved"))
        val form = AddHikePlaceRoute(HikeId("saved"), 47.7, 12.8)
        val placeRoute = HikePlaceDetailRoute(HikeId("saved"), "place")
        val finishers = listOf<(OpenHikesNavigator) -> Unit>(
            { it.replace(TrailMakerRoute, saved) },
            { navigator -> navigator.removeRoutesMatching { it == TrailMakerRoute } }
        )
        for (finish in finishers) {
            val backStack = NavBackStack<NavKey>(MapHomeRoute, TrailMakerRoute, saved, form)
            val navigator = OpenHikesNavigator(backStack)
            navigator.returnTo(saved)

            finish(navigator)

            assertThat(backStack.toList()).containsExactly(MapHomeRoute, saved, form).inOrder()
            assertThat(navigator.backRequestedOn).isEqualTo(form)
            // The form's save goes back to the hike asked for, not on to the new place.
            navigator.replaceTop(placeRoute)
            assertThat(backStack.toList()).containsExactly(MapHomeRoute, saved).inOrder()
            assertThat(navigator.backRequestedOn).isNull()
        }
    }

    @Test
    fun aScreenToOpenNextOpensOverTheOneReturnedToAndUnderTheOneThatHoldsItUp() {
        val trail = HikeDetailRoute(HikeId("h-1"))
        val summary = WalkSummaryRoute(HikeId("h-1"), "walk")
        val form = AddHikePlaceRoute(HikeId("h-1"), 47.7, 12.8)

        for (open in listOf(listOf(trail), listOf(trail, MapModesRoute), emptyList())) {
            val backStack = NavBackStack<NavKey>(MapHomeRoute, *open.toTypedArray())
            val navigator = OpenHikesNavigator(backStack)
            navigator.returnTo(trail, next = summary)
            assertThat(backStack.toList()).containsExactly(MapHomeRoute, trail, summary).inOrder()
            assertThat(navigator.backRequestedOn).isNull()
            assertThat(navigator.returnedTo).isNull()
        }

        val backStack = NavBackStack<NavKey>(MapHomeRoute, trail, MapModesRoute, form)
        val navigator = OpenHikesNavigator(backStack)
        navigator.returnTo(trail, next = summary)
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, trail, summary, form).inOrder()
        assertThat(navigator.backRequestedOn).isEqualTo(form)

        navigator.pop()
        assertThat(navigator.currentRoute).isEqualTo(summary)
        assertThat(navigator.backRequestedOn).isNull()
    }

    @Test
    fun aScreenBroughtBackFromUnderOthersIsToldSoUntilItTakesNote() {
        val form = AddHikePlaceRoute(HikeId("h-1"), 47.7, 12.8)
        val backStack = NavBackStack<NavKey>(MapHomeRoute, TrailMakerRoute)
        val navigator = OpenHikesNavigator(backStack)

        // In front already, or reached with Back, it was not brought back.
        navigator.returnTo(TrailMakerRoute)
        assertThat(navigator.returnedTo).isNull()
        navigator.navigate(WeatherDetailRoute)
        navigator.pop()
        assertThat(navigator.returnedTo).isNull()

        navigator.navigate(WeatherDetailRoute)
        navigator.returnTo(TrailMakerRoute)
        assertThat(navigator.returnedTo).isEqualTo(TrailMakerRoute)
        navigator.onBackRequestTaken(TrailMakerRoute)
        assertThat(navigator.returnedTo).isNull()

        // A screen that held the request up is left first.
        navigator.navigate(form)
        navigator.returnTo(TrailMakerRoute)
        assertThat(navigator.returnedTo).isNull()
        navigator.pop()
        assertThat(navigator.returnedTo).isEqualTo(TrailMakerRoute)

        // What takes its place, or opens over it, was not asked for.
        navigator.replaceTop(RecordingRoute)
        assertThat(navigator.returnedTo).isNull()
        navigator.navigate(form)
        navigator.returnTo(RecordingRoute)
        navigator.onBackRequestTaken(form)
        navigator.pop()
        assertThat(navigator.returnedTo).isNull()
    }

    @Test
    fun aRequestIsOverOnceTheScreenItLeadsToIsGone() {
        val trail = HikeDetailRoute(HikeId("h-1"))
        val form = AddHikePlaceRoute(HikeId("h-2"), 47.7, 12.8)
        val backStack = NavBackStack<NavKey>(MapHomeRoute, trail, TrailMakerRoute, form)
        val navigator = OpenHikesNavigator(backStack)
        navigator.returnTo(trail)
        assertThat(navigator.backRequestedOn).isEqualTo(form)

        navigator.removeRoutesForHike(trail.hikeId)

        assertThat(backStack.toList()).containsExactly(MapHomeRoute, TrailMakerRoute, form).inOrder()
        assertThat(navigator.backRequestedOn).isNull()
    }
}
