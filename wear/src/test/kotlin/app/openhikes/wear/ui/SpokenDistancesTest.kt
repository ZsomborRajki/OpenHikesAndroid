package app.openhikes.wear.ui

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.wear.compose.material3.AppScaffold
import app.openhikes.core.common.watch.WaitingWalks
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.JunctionCue
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.core.model.WatchFollowPosition
import app.openhikes.core.model.WatchFollowReading
import app.openhikes.core.model.WatchJunctionAhead
import app.openhikes.core.model.WatchPhoneLinkState
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.model.WatchTrail
import app.openhikes.wear.follow.ShownJunctionCue
import app.openhikes.wear.follow.TrailFollowState
import app.openhikes.wear.record.WatchRecordingFixtures
import app.openhikes.wear.record.WatchRecordingState
import app.openhikes.wear.record.WatchStopOutcome
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * TalkBack is given every distance on the watch's own screens in words, never the abbreviation
 * drawn, in the sentence and the language drawn around it.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w227dp-h227dp-round-watch")
class SpokenDistancesTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val trail = WatchTrail(
        hikeId = "hike-1",
        title = "Thumsee Loop",
        points = listOf(GeoCoordinate(47.0, 12.0), GeoCoordinate(47.01, 12.0)),
        pauseIndices = emptyList(),
        junctions = emptyList(),
        lengthMeters = 4_828.0,
        toleranceMeters = 2.0,
        sentAtEpochMillis = 1L
    )
    private val following = TrailFollowState(
        hikeId = "hike-2",
        title = "Ridge",
        reading = WatchFollowReading(
            isOnTrail = true,
            coveredFraction = 0.25,
            metersLeft = 3_600.0,
            nextJunction = WatchJunctionAhead(JunctionManeuver.KEEP_LEFT, 140.0),
            hasReachedEnd = false
        ),
        cue = ShownJunctionCue(7, JunctionCue(0, JunctionManeuver.TURN_RIGHT, metersAhead = 40.0))
    )
    private val recording = WatchRecordingFixtures.active(distanceMeters = 2_414.0)

    @Test
    fun theHomeListReadsItsDistancesInKilometers() {
        showHome(DistanceUnit.METRIC)

        assertRead(WatchTestTags.RECORD_HIKE, "2.4 kilometers")
        assertRead(WatchTestTags.FOLLOWING, "3.6 kilometers left")
        assertRead(WatchTestTags.trailRow("hike-1"), "4.8 kilometers")
    }

    @Test
    fun theHomeListReadsItsDistancesInMiles() {
        showHome(DistanceUnit.IMPERIAL)

        assertRead(WatchTestTags.RECORD_HIKE, "1.5 miles")
        assertRead(WatchTestTags.FOLLOWING, "2.2 miles left")
        assertRead(WatchTestTags.trailRow("hike-1"), "3.0 miles")
    }

    @Test
    @Config(qualifiers = "fr-w227dp-h227dp-round-watch")
    fun theHomeListReadsItsDistancesInFrench() {
        showHome(DistanceUnit.METRIC)

        assertRead(WatchTestTags.RECORD_HIKE, "2,4\u00A0kilomètres")
        assertRead(WatchTestTags.FOLLOWING, "Encore 3,6\u00A0kilomètres")
        assertRead(WatchTestTags.trailRow("hike-1"), "4,8\u00A0kilomètres")
    }

    @Test
    fun aTrailsPageReadsItsLength() {
        content {
            TrailDetailScreen(
                trail = trail,
                distanceUnit = DistanceUnit.IMPERIAL,
                isFollowing = false,
                needsPermission = false,
                serviceRefused = false,
                onFollow = {},
                onOpenFollow = {},
                onOpenMap = {},
                onRemove = {}
            )
        }

        composeRule.onNodeWithContentDescription("3.0 miles").assertExists()
    }

    @Test
    fun aFollowReadsWhatIsLeftAndItsTurnsInMeters() {
        showFollow(DistanceUnit.METRIC)

        assertWarned("Turn right at the junction in 40 meters")
        assertRead(WatchTestTags.FOLLOW_LEFT, "3.6 kilometers left")
        assertRead(WatchTestTags.NEXT_JUNCTION, "Keep left at the fork in 140 meters")
    }

    /** The warning's feet are rounded as they are drawn. */
    @Test
    fun aFollowReadsWhatIsLeftAndItsTurnsInFeet() {
        showFollow(DistanceUnit.IMPERIAL)

        assertWarned("Turn right at the junction in 150 feet")
        assertRead(WatchTestTags.FOLLOW_LEFT, "2.2 miles left")
        assertRead(WatchTestTags.NEXT_JUNCTION, "Keep left at the fork in 459 feet")
    }

    @Test
    @Config(qualifiers = "fr-w227dp-h227dp-round-watch")
    fun aFollowReadsWhatIsLeftAndTheNextTurnInFrench() {
        showFollow(DistanceUnit.METRIC)

        assertRead(WatchTestTags.FOLLOW_LEFT, "Encore 3,6\u00A0kilomètres")
        assertRead(WatchTestTags.NEXT_JUNCTION, "Dans 140\u00A0mètres, restez à gauche à la bifurcation")
    }

    @Test
    fun thePhonesHikeReadsItsDistance() {
        val held = WatchPhoneLinkState().received(
            WatchPhoneRecording(
                state = WatchPhoneRecordingState.RECORDING,
                elapsedSeconds = 754.0,
                distanceMeters = 2_414.0,
                distanceUnit = DistanceUnit.METRIC,
                trailName = null,
                isAutoPaused = false,
                updatedAtEpochMillis = 1L,
                recordingToken = PhoneRecordingWireHarness.SESSION_A
            ),
            atMonotonicMillis = 0L
        )
        var unit by mutableStateOf(DistanceUnit.METRIC)
        content {
            PhoneRecordingScreen(
                state = held,
                distanceUnit = unit,
                onPress = { _, _ -> },
                onAcknowledgeRefusal = {},
                nowMonotonicMillis = { 0L }
            )
        }
        assertRead(WatchTestTags.DISTANCE, "2.4 kilometers")

        unit = DistanceUnit.IMPERIAL
        assertRead(WatchTestTags.DISTANCE, "1.5 miles")
    }

    @Test
    fun theWatchsHikeReadsItsDistanceWhileItRunsAndOnceStopped() {
        var state by mutableStateOf<WatchRecordingState>(recording)
        content {
            WatchRecordingScreen(
                state = state,
                distanceUnit = DistanceUnit.IMPERIAL,
                waiting = WaitingWalks(isLoaded = true),
                needsPermission = false,
                actions = WatchRecordingActions(),
                nowEpochMillis = { WatchRecordingFixtures.START_MILLIS }
            )
        }
        assertRead(WatchTestTags.RECORD_DISTANCE, "1.5 miles")

        state = WatchRecordingState.Stopped(WatchStopOutcome.Kept("walk-1", 4_828.0))
        assertRead(WatchTestTags.RECORD_DISTANCE, "3.0 miles")
    }

    private fun showHome(unit: DistanceUnit) = content {
        WatchHomeScreen(
            watch = recording,
            waitingCount = 0,
            phone = WatchPhoneRecordingDisplay.NotRecording,
            trails = listOf(trail),
            following = following,
            distanceUnit = unit,
            onOpenRecord = {},
            onOpenPhone = {},
            onOpenFollow = {},
            onOpenTrail = {}
        )
    }

    private fun showFollow(unit: DistanceUnit) = content {
        TrailFollowScreen(
            state = following,
            position = remember {
                mutableStateOf<WatchFollowPosition?>(
                    WatchFollowPosition(
                        coordinate = GeoCoordinate(47.0, 12.0),
                        courseDegrees = null,
                        fixEpochMillis = 0L,
                        takenAtMillis = 0L,
                        nearestOnTrail = GeoCoordinate(47.0, 12.0),
                        offTrailMeters = 0.0
                    )
                )
            },
            elapsedRealtimeMillis = { 0L },
            distanceUnit = unit,
            onOpenMap = {},
            onStop = {},
            onDismissCue = {}
        )
    }

    private fun content(block: @Composable () -> Unit) {
        composeRule.setContent { OpenHikesWatchTheme(useDynamicColor = false) { AppScaffold { block() } } }
    }

    private fun assertRead(tag: String, spoken: String) {
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag(tag))
        composeRule.onNodeWithTag(tag).assert(isReadAs(spoken))
    }

    /** One sentence, announced as it comes up. */
    private fun assertWarned(spoken: String) {
        composeRule.onNodeWithTag(WatchTestTags.JUNCTION_CUE)
            .assert(isReadAs(spoken))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
    }

    private fun isReadAs(spoken: String) =
        SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(spoken))
}
