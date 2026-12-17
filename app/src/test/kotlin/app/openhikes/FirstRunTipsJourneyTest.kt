package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.CommunityScenarios
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.feature.community.CommunitySessionStore
import app.openhikes.launch.LaunchConfigReader
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import app.openhikes.testing.JourneyApplication_Application
import java.io.File
import java.time.Duration
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
@Suppress("TooManyFunctions")
class FirstRunTipsJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var clock: TestClock

    @Inject
    lateinit var locationFeed: FakeLocationFeed

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    lateinit var communitySessionStore: CommunitySessionStore

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() = runBlocking {
        communitySessionStore.stopBrowsing()
        recordingController.discard()
        journalDir.deleteRecursively()
        Unit
    }

    @Test
    fun mainScreenTipsComeOneAtATimeAcrossRecordChipsAndAreaSearch() {
        ActivityScenario.launch<MainActivity>(
            buildIntent(showsTips = true, communityScenario = CommunityScenarios.CURATED)
        ).use {
            composeRule.waitUntilAtLeastOneExists(hasText("Record a Hike", substring = true), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TIP).assertIsDisplayed()
            composeRule.onNodeWithText("Make a Trail", substring = true).assertDoesNotExist()

            composeRule.onNodeWithTag(OpenHikesTestTags.firstRunTipClose(FirstRunTip.RECORD_HIKE.stableId))
                .performClick()
            composeRule.waitUntilAtLeastOneExists(hasText("Make a Trail", substring = true), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithText("Record a Hike", substring = true).assertDoesNotExist()

            composeRule.onNodeWithTag(OpenHikesTestTags.firstRunTipClose(FirstRunTip.MAKE_TRAIL.stableId))
                .performClick()
            composeRule.waitUntilAtLeastOneExists(hasText("Find Trails", substring = true), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TIP).assertIsDisplayed()
            composeRule.onNodeWithText("Make a Trail", substring = true).assertDoesNotExist()

            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).performClick()
            composeRule.waitUntilDoesNotExist(hasText("Find Trails", substring = true), WAIT_TIMEOUT_MILLIS)

            composeRule.waitUntilAtLeastOneExists(
                hasText("Search Somewhere Else", substring = true),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TIP).assertIsDisplayed()

            composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_SEARCH_THIS_AREA).performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.MAP_TIP), WAIT_TIMEOUT_MILLIS)
        }
    }

    @Test
    fun hikerWithExistingHikesIsNeverToldHowToMakeOne() {
        ActivityScenario.launch<MainActivity>(
            buildIntent(
                showsTips = true,
                communityScenario = CommunityScenarios.CURATED,
                seedHikes = 1
            )
        ).use {
            composeRule.waitUntilAtLeastOneExists(hasText("Find Trails", substring = true), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TIP).assertIsDisplayed()
            composeRule.onNodeWithText("Record a Hike", substring = true).assertDoesNotExist()
            composeRule.onNodeWithText("Make a Trail", substring = true).assertDoesNotExist()
        }
    }

    @Test
    fun findTrailsTipMovesIntoTheExpandedSheetWhereItCanStillBeDismissed() {
        ActivityScenario.launch<MainActivity>(
            buildIntent(
                showsTips = true,
                communityScenario = CommunityScenarios.CURATED,
                seedHikes = 1
            )
        ).use {
            composeRule.waitUntilAtLeastOneExists(hasText("Find Trails", substring = true), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TIP).assertIsDisplayed()

            // Fully expanded, the sheet covers the tip's spot over the map and stops beneath the
            // chips, so the tip moves to the top of the sheet instead of disappearing.
            composeRule.onNodeWithTag(OpenHikesTestTags.SHEET_DRAG_HANDLE).performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.MAP_TIP), WAIT_TIMEOUT_MILLIS)
            val tipTag = OpenHikesTestTags.firstRunTip(FirstRunTip.COMMUNITY_TAB.stableId)
            composeRule.waitUntilExactlyOneExists(hasTestTag(tipTag), WAIT_TIMEOUT_MILLIS)
            val chip = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY)
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            val sheet = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).getUnclippedBoundsInRoot()
            val tip = composeRule.onNodeWithTag(tipTag).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertThat(tip.top.value).isAtLeast(sheet.top.value)
            assertThat(tip.top.value).isAtLeast(chip.bottom.value)
            composeRule.onAllNodesWithText("Find Trails", substring = true).assertCountEquals(1)

            composeRule.onNodeWithTag(OpenHikesTestTags.firstRunTipClose(FirstRunTip.COMMUNITY_TAB.stableId))
                .performClick()
            composeRule.waitUntilDoesNotExist(hasText("Find Trails", substring = true), WAIT_TIMEOUT_MILLIS)

            // Lowering the sheet does not bring the dismissed tip back over the map.
            composeRule.onNodeWithTag(OpenHikesTestTags.SHEET_DRAG_HANDLE).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Find Trails", substring = true).assertDoesNotExist()
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TIP).assertDoesNotExist()
        }
    }

    @Test
    fun recordTipUsedFromItsButtonLeavesMakeATrailItsTurnAfterSavingFirstHike() {
        ActivityScenario.launch<MainActivity>(
            buildIntent(showsTips = true, enableLocation = true)
        ).use {
            composeRule.waitUntilAtLeastOneExists(hasText("Record a Hike", substring = true), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), WAIT_TIMEOUT_MILLIS)
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                recordingController.state.value.isCapturingFixes
            }

            emitTwoWalkFixes()
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                recordingController.state.value.phase == RecordingPhase.RECORDING &&
                    recordingController.stats.value.pointCount >= 2
            }

            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.RECORDING_STOP_NAME_FIELD),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_NAME_FIELD)
                .performTextReplacement("First Walk")
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_SAVE_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), WAIT_TIMEOUT_MILLIS)

            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_BACK).performClick()
            composeRule.waitUntilAtLeastOneExists(hasText("Make a Trail", substring = true), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TIP).assertIsDisplayed()
            composeRule.onNodeWithText("Record a Hike", substring = true).assertDoesNotExist()
        }
    }

    @Test
    fun recordingTipsComeOneAtATimeAndStayClosed() {
        ActivityScenario.launch<MainActivity>(
            buildIntent(
                showsTips = true,
                enableLocation = true,
                trailPointsScenario = "seeded"
            )
        ).use {
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), WAIT_TIMEOUT_MILLIS)
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                recordingController.state.value.isCapturingFixes
            }

            // Waiting for the first fix shows no Add Place tip yet.
            composeRule.onNodeWithTag(OpenHikesTestTags.firstRunTip(FirstRunTip.ADD_PLACE.stableId))
                .assertDoesNotExist()

            emitSingleFix(GeoCoordinate(47.71842, 12.83177))
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.firstRunTip(FirstRunTip.ADD_PLACE.stableId)),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithText("Mark a Place", substring = true).assertIsDisplayed()

            composeRule.onNodeWithTag(OpenHikesTestTags.firstRunTipClose(FirstRunTip.ADD_PLACE.stableId))
                .performClick()
            composeRule.waitUntilDoesNotExist(
                hasTestTag(OpenHikesTestTags.firstRunTip(FirstRunTip.ADD_PLACE.stableId)),
                WAIT_TIMEOUT_MILLIS
            )

            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ADD_PLACE_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.RECORDING_PLACE_SHEET),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.firstRunTip(FirstRunTip.PLACES_NEARBY.stableId)),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithText("What’s Around You", substring = true).assertIsDisplayed()

            composeRule.onNodeWithTag(OpenHikesTestTags.firstRunTipClose(FirstRunTip.PLACES_NEARBY.stableId))
                .performClick()
            composeRule.waitUntilDoesNotExist(
                hasTestTag(OpenHikesTestTags.firstRunTip(FirstRunTip.PLACES_NEARBY.stableId)),
                WAIT_TIMEOUT_MILLIS
            )

            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_PLACES_NEARBY).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PLACES_NEARBY_LIST), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_NEARBY_BACK).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), WAIT_TIMEOUT_MILLIS)

            composeRule.onNodeWithTag(OpenHikesTestTags.firstRunTip(FirstRunTip.ADD_PLACE.stableId))
                .assertDoesNotExist()
            composeRule.onNodeWithTag(OpenHikesTestTags.firstRunTip(FirstRunTip.PLACES_NEARBY.stableId))
                .assertDoesNotExist()
        }
    }

    @Test
    fun mapModesOfflineTipAndTrailMakerTipsRetireOnUseAndDismiss() {
        ActivityScenario.launch<MainActivity>(
            buildIntent(
                showsTips = true,
                trailGraph = TestFixtures.THUMSEE_LOOP_TRAILS_GRAPH_NAME
            )
        ).use {
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_MODES_BUTTON), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_MODES_SCREEN), WAIT_TIMEOUT_MILLIS)

            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_SCREEN).performScrollToKey("offline-maps")
            composeRule.onNodeWithTag(OpenHikesTestTags.firstRunTip(FirstRunTip.OFFLINE_MAPS.stableId))
                .assertIsDisplayed()
            composeRule.onNodeWithText("Use the Map with No Signal", substring = true).assertIsDisplayed()

            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_OFFLINE_MAPS).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_BACK).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_MODES_BUTTON), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_MODES_SCREEN), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_SCREEN).performScrollToKey("offline-maps")
            composeRule.onNodeWithTag(OpenHikesTestTags.firstRunTip(FirstRunTip.OFFLINE_MAPS.stableId))
                .assertDoesNotExist()

            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_CLOSE).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_MAKER_SCREEN), WAIT_TIMEOUT_MILLIS)

            // Empty draft withholds maker tips.
            composeRule.onNodeWithTag(OpenHikesTestTags.firstRunTip(FirstRunTip.MAKER_MAP_STOPS.stableId))
                .assertDoesNotExist()

            // Fill Start and Destination via search so MAKER_MAP_STOPS appears once a route exists.
            pickTrailStopViaMyLocationOrDrop(renderer, GeoCoordinate(47.71842, 12.831774))
            // First drop already retired MAKER_MAP_STOPS, so verify the stops tip stays retired.
            pickTrailStopViaMyLocationOrDrop(renderer, GeoCoordinate(47.724008, 12.829098))
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.trailDraftPoint(2)), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.firstRunTip(FirstRunTip.MAKER_MAP_STOPS.stableId))
                .assertDoesNotExist()
        }
    }

    @Test
    fun openingOfflineMapsFromSettingsRetiresMapModesOfflineTip() {
        ActivityScenario.launch<MainActivity>(buildIntent(showsTips = true)).use {
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.SETTINGS_BUTTON),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.SETTINGS_SCREEN),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_SCREEN).performScrollToKey("storage")
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_OFFLINE_MAPS).performScrollTo().performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_BACK).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.SETTINGS_CLOSE),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_CLOSE).performClick()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_MODES_BUTTON), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_MODES_SCREEN), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_SCREEN).performScrollToKey("offline-maps")
            composeRule.onNodeWithTag(OpenHikesTestTags.firstRunTip(FirstRunTip.OFFLINE_MAPS.stableId))
                .assertDoesNotExist()
        }
    }

    @Test
    fun tipsRemainDisabledInUiTestsWhenFlagIsNotSet() {
        ActivityScenario.launch<MainActivity>(
            buildIntent(showsTips = false, communityScenario = CommunityScenarios.CURATED)
        ).use {
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TIP).assertDoesNotExist()
            composeRule.onNodeWithText("Find Trails", substring = true).assertDoesNotExist()
        }
    }

    private fun pickTrailStopViaMyLocationOrDrop(renderer: FakeTrailMapRenderer, coordinate: GeoCoordinate) {
        composeRule.runOnIdle { renderer.simulateTrailDraftLongPress(coordinate) }
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP), WAIT_TIMEOUT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP).performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_SHEET), WAIT_TIMEOUT_MILLIS)
    }

    private fun emitSingleFix(coordinate: GeoCoordinate) {
        val fix = LocationFix(
            latitude = coordinate.latitude,
            longitude = coordinate.longitude,
            timestampEpochMillis = clock.now().toEpochMilli(),
            horizontalAccuracyMeters = 4.0,
            elevationMeters = 530.0,
            verticalAccuracyMeters = 3.0,
            speedMps = 1.4
        )
        runBlocking { locationFeed.emitFix(fix) }
    }

    private fun emitTwoWalkFixes() {
        emitSingleFix(GeoCoordinate(47.71842, 12.83177))
        clock.advanceBy(Duration.ofSeconds(15))
        emitSingleFix(GeoCoordinate(47.71920, 12.83090))
    }

    private fun buildIntent(
        showsTips: Boolean,
        communityScenario: String? = null,
        seedHikes: Int = 0,
        enableLocation: Boolean = false,
        trailPointsScenario: String? = null,
        trailGraph: String? = null
    ): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            if (showsTips) putExtra(LaunchConfigReader.EXTRA_TIPS, "true")
            if (communityScenario != null) putExtra(LaunchConfigReader.EXTRA_COMMUNITY, communityScenario)
            if (seedHikes > 0) putExtra(LaunchConfigReader.EXTRA_SEED_HIKES, seedHikes.toString())
            if (enableLocation) putExtra(LaunchConfigReader.EXTRA_ENABLE_LOCATION, "true")
            if (trailPointsScenario != null) putExtra(LaunchConfigReader.EXTRA_TRAIL_POINTS, trailPointsScenario)
            if (trailGraph != null) putExtra(LaunchConfigReader.EXTRA_TRAIL_GRAPH, trailGraph)
        }
    }

    private companion object {
        const val WAIT_TIMEOUT_MILLIS = JOURNEY_WAIT_MILLIS
    }
}
