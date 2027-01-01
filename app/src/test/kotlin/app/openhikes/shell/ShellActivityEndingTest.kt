package app.openhikes.shell

import androidx.navigation3.runtime.NavKey
import app.openhikes.core.model.ActivityEnding
import app.openhikes.core.model.HikeId
import app.openhikes.core.ui.navigation.AddHikePlaceRoute
import app.openhikes.core.ui.navigation.HikeDetailRoute
import app.openhikes.core.ui.navigation.HikePlaceDetailRoute
import app.openhikes.core.ui.navigation.MapHomeRoute
import app.openhikes.core.ui.navigation.MapModesRoute
import app.openhikes.core.ui.navigation.PlacesNearbyRoute
import app.openhikes.core.ui.navigation.RecordingRoute
import app.openhikes.core.ui.navigation.RouteEditRoute
import app.openhikes.core.ui.navigation.RouteStyleRoute
import app.openhikes.core.ui.navigation.TrailMakerRoute
import app.openhikes.core.ui.navigation.WalkSummaryRoute
import app.openhikes.core.ui.navigation.WeatherDetailRoute
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Where the shell goes when an activity ends from the map. The hike or the summary it leads to waits
 * under an open form, which is handed Back first: closing it would end a save under way.
 */
class ShellActivityEndingTest {
    private val trailId = HikeId("trail")
    private val trail = HikeDetailRoute(trailId)
    private val summary = WalkSummaryRoute(trailId, "walk-1")
    private val finished = ActivityEnding.TrailFinished(trailId, summary.walkId)
    private val addPlace = AddHikePlaceRoute(trailId, 47.7, 12.8)
    private val newPlace = HikePlaceDetailRoute(trailId, "place")
    private val editRoute = RouteEditRoute(trailId)
    private val otherTrail = HikeDetailRoute(HikeId("other"))
    private val otherEdit = RouteEditRoute(HikeId("other"))
    private val recordedId = HikeId("recorded")
    private val recorded = HikeDetailRoute(recordedId)
    private val recordedPlace = AddHikePlaceRoute(recordedId, 47.7, 12.8)

    @Test
    fun aWalkEndedUnderAddPlaceShowsItsSummaryOnceThePlaceIsSaved() {
        val controllers = shellControllersOn(MapHomeRoute, trail, addPlace)

        controllers.end(walk())

        controllers.assertScreens(MapHomeRoute, trail, summary, addPlace)
        assertThat(controllers.navigator.backRequestedOn).isEqualTo(addPlace)
        // What the form does with a place just saved, which opens the place when nothing else waits.
        controllers.navigator.replaceTop(newPlace)
        controllers.assertScreens(MapHomeRoute, trail, summary)
        assertThat(controllers.navigator.backRequestedOn).isNull()
    }

    @Test
    fun aWalkEndedUnderEditRouteShowsItsSummaryOnceTheEditIsSaved() {
        val controllers = shellControllersOn(MapHomeRoute, trail, editRoute, detent = SheetDetent.PEEK)

        controllers.end(walk())

        controllers.assertScreens(MapHomeRoute, trail, summary, editRoute)
        assertThat(controllers.navigator.backRequestedOn).isEqualTo(editRoute)
        assertThat(controllers.sheetDetent).isEqualTo(SheetDetent.HALF)
        controllers.navigator.removeRoutesMatching { it == editRoute }
        controllers.assertScreens(MapHomeRoute, trail, summary)
    }

    @Test
    fun aHikerWhoStaysInTheFormIsOneBackAwayFromTheSummary() {
        val controllers = shellControllersOn(MapHomeRoute, trail, addPlace)
        controllers.end(walk())

        controllers.navigator.onBackRequestTaken(addPlace)
        controllers.assertScreens(MapHomeRoute, trail, summary, addPlace)

        controllers.navigator.replaceTop(newPlace)
        controllers.assertScreens(MapHomeRoute, trail, summary, newPlace)
        controllers.navigator.pop()
        controllers.assertScreens(MapHomeRoute, trail, summary)
    }

    @Test
    fun screensThatHoldNothingUpCloseAndEveryOneThatMayIsAskedInTurn() {
        val controllers =
            shellControllersOn(MapHomeRoute, trail, RouteStyleRoute(trailId), TrailMakerRoute, otherTrail, otherEdit)

        controllers.end(walk())

        controllers.assertScreens(MapHomeRoute, trail, summary, TrailMakerRoute, otherEdit)
        assertThat(controllers.navigator.backRequestedOn).isEqualTo(otherEdit)
        controllers.navigator.pop()
        assertThat(controllers.navigator.backRequestedOn).isEqualTo(TrailMakerRoute)
        controllers.navigator.pop()
        controllers.assertScreens(MapHomeRoute, trail, summary)
    }

    @Test
    fun aWalkWhoseTrailIsNotOpenLeavesAnotherHikesEditUnderItsSummary() {
        val controllers = shellControllersOn(MapHomeRoute, otherTrail, otherEdit)

        controllers.end(walk())

        controllers.assertScreens(MapHomeRoute, otherTrail, otherEdit, trail, summary)
        assertThat(controllers.navigator.backRequestedOn).isNull()
    }

    @Test
    fun anotherEndingWhileTheFirstWaitsLosesNeitherItsScreenNorTheForm() {
        val controllers = shellControllersOn(MapHomeRoute, trail, addPlace)
        controllers.end(walk())

        controllers.end(walk("walk-2"))
        val second = WalkSummaryRoute(trailId, "walk-2")
        controllers.assertScreens(MapHomeRoute, trail, second, addPlace)
        assertThat(controllers.navigator.backRequestedOn).isEqualTo(addPlace)

        controllers.end(ActivityEnding.RecordingSaved(recordedId))
        controllers.assertScreens(MapHomeRoute, trail, second, addPlace, recorded)
    }

    @Test
    fun aRecordingSavedUnderAddPlaceShowsTheHikeInItsPlaceOnceThePlaceIsSaved() {
        val controllers =
            shellControllersOn(MapHomeRoute, RecordingRoute, PlacesNearbyRoute(recordedId), recordedPlace)

        controllers.end(ActivityEnding.RecordingSaved(recordedId))

        controllers.assertScreens(MapHomeRoute, recorded, recordedPlace)
        assertThat(controllers.navigator.backRequestedOn).isEqualTo(recordedPlace)
        controllers.navigator.replaceTop(HikePlaceDetailRoute(recordedId, "place"))
        controllers.assertScreens(MapHomeRoute, recorded)
    }

    @Test
    fun aScreenThatCoversAddPlaceClosesAndThePlaceIsStillWaitedFor() {
        for (cover in listOf(MapModesRoute, WeatherDetailRoute, otherTrail)) {
            val recording = shellControllersOn(MapHomeRoute, RecordingRoute, recordedPlace, cover)
            recording.end(ActivityEnding.RecordingSaved(recordedId))
            recording.assertScreens(MapHomeRoute, recorded, recordedPlace)
            assertThat(recording.navigator.backRequestedOn).isEqualTo(recordedPlace)

            val walk = shellControllersOn(MapHomeRoute, trail, addPlace, cover)
            walk.end(walk())
            walk.assertScreens(MapHomeRoute, trail, summary, addPlace)
            assertThat(walk.navigator.backRequestedOn).isEqualTo(addPlace)
        }
    }

    @Test
    fun aTrailMakerOverTheRecordingsAddPlaceIsAskedFirstAndThenThePlace() {
        val controllers = shellControllersOn(MapHomeRoute, RecordingRoute, recordedPlace, TrailMakerRoute)

        controllers.end(ActivityEnding.RecordingSaved(recordedId))

        controllers.assertScreens(MapHomeRoute, recorded, recordedPlace, TrailMakerRoute)
        assertThat(controllers.navigator.backRequestedOn).isEqualTo(TrailMakerRoute)
        controllers.navigator.pop()
        assertThat(controllers.navigator.backRequestedOn).isEqualTo(recordedPlace)
        controllers.navigator.pop()
        controllers.assertScreens(MapHomeRoute, recorded)
    }

    /** Its route edit is about another hike and was not saved yet: handing it Back would lose it. */
    @Test
    fun anotherHikesEditOverTheRecordingsAddPlaceStaysOpenAndSoDoesThePlace() {
        val controllers = shellControllersOn(MapHomeRoute, RecordingRoute, recordedPlace, otherTrail, otherEdit)

        controllers.end(ActivityEnding.RecordingSaved(recordedId))

        controllers.assertScreens(MapHomeRoute, recordedPlace, otherTrail, otherEdit, recorded)
        assertThat(controllers.navigator.backRequestedOn).isNull()
    }

    @Test
    fun aHikeThatIsGoneTakesItsFormAndWhatWaitedUnderItAlong() {
        val discarded = shellControllersOn(MapHomeRoute, RecordingRoute, recordedPlace)
        discarded.end(ActivityEnding.RecordingDiscarded(recordedId))
        discarded.assertScreens(MapHomeRoute)

        val deleted = shellControllersOn(MapHomeRoute, trail, addPlace)
        deleted.end(walk())
        deleted.navigator.removeRoutesForHike(trailId)
        deleted.assertScreens(MapHomeRoute)
        assertThat(deleted.navigator.backRequestedOn).isNull()
    }

    @Test
    fun aFinishedTrailOpensItsSummaryOverMyHikesAndOverItsOwnScreen() {
        val home = shellControllersOn(MapHomeRoute, detent = SheetDetent.PEEK)
        home.end(finished)
        home.assertScreens(MapHomeRoute, trail, summary)
        assertThat(home.sheetDetent).isEqualTo(SheetDetent.HALF)

        val details = shellControllersOn(MapHomeRoute, trail)
        details.end(finished)
        details.assertScreens(MapHomeRoute, trail, summary)
    }

    @Test
    fun aFinishedTrailClosesNoOtherScreenAndAsksNoneToClose() {
        val earlierSummary = WalkSummaryRoute(trailId, "walk-0")
        for (top in listOf(TrailMakerRoute, otherTrail, editRoute, addPlace, earlierSummary, MapModesRoute)) {
            val controllers = shellControllersOn(MapHomeRoute, trail, top, detent = SheetDetent.PEEK)
            controllers.end(finished)
            controllers.assertScreens(MapHomeRoute, trail, top)
            assertThat(controllers.navigator.backRequestedOn).isNull()
            assertThat(controllers.sheetDetent).isEqualTo(SheetDetent.PEEK)
        }
    }

    @Test
    fun aFinishedTrailLeavesCommunityTrailsAndASearchAlone() {
        val community = shellControllersOn(MapHomeRoute).apply { isCommunitySelected = true }
        community.end(finished)
        community.assertScreens(MapHomeRoute)

        val openSearch = shellControllersOn(MapHomeRoute).apply { isSearchActive = true }
        openSearch.end(finished)
        openSearch.assertScreens(MapHomeRoute)

        val typedSearch = shellControllersOn(MapHomeRoute)
        typedSearch.end(finished, query = "Ridge")
        typedSearch.assertScreens(MapHomeRoute)
    }

    @Test
    fun aFinishedTrailLeavesAnOpenQuestionAndItsScreenAlone() {
        for (screens in listOf(listOf(MapHomeRoute), listOf(MapHomeRoute, trail))) {
            val controllers = shellControllersOn(*screens.toTypedArray())
            controllers.end(finished, isUnderDialog = true)
            controllers.assertScreens(*screens.toTypedArray())
        }
    }

    @Test
    fun aWalkItsTrailWasRedrawnUnderShowsItsSummaryOnItsOwnScreenOnly() {
        val redrawn = ActivityEnding.TrailRedrawn(trailId, summary.walkId)
        val details = shellControllersOn(MapHomeRoute, trail)
        details.end(redrawn)
        details.assertScreens(MapHomeRoute, trail, summary)

        val home = shellControllersOn(MapHomeRoute)
        home.end(redrawn)
        home.assertScreens(MapHomeRoute)
    }

    private fun walk(walkId: String = summary.walkId) = ActivityEnding.WalkKept(trailId, walkId)

    private fun ShellNavControllers.end(ending: ActivityEnding, query: String = "", isUnderDialog: Boolean = false) =
        handleActivityEnding(this, ending, { query }, { isUnderDialog }, onExitSearch = {})

    private fun ShellNavControllers.assertScreens(vararg routes: NavKey) =
        assertThat(backStack.toList()).containsExactlyElementsIn(routes).inOrder()
}
