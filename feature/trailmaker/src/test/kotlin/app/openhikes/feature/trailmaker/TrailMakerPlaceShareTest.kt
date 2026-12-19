package app.openhikes.feature.trailmaker

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.StoredTrailDraft
import app.openhikes.core.model.TrailWaypoint
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.FakeTrailLegRouter
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeStopPlaceSearchSource
import app.openhikes.core.testing.android.FakeTrailDraftRepository
import app.openhikes.core.testing.android.FakeTrailGraphCoverage
import app.openhikes.core.testing.android.FakeTrailStopGround
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.share.PhotoShareSheet
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailMakerPlaceShareTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    @get:Rule
    val composeRule = createComposeRule(effectContext = testDispatcher)

    private val launchedIntents = mutableListOf<Intent>()
    private var failureToThrow: Throwable? = null
    private var hostKey by mutableStateOf(0)

    @Test
    fun placeShareFailureAllowsRetryWithoutLosingCardChecksIntentPayloadAndRecreationDoesNotReopenChooser() =
        runTest(testDispatcher) {
            val viewModel = trailMakerWithPlaceCard()
            failureToThrow = ActivityNotFoundException("no chooser")
            host(viewModel)

            // First attempt: missing chooser shows error dialog without losing the place card.
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_SHARE).performClick()
            composeRule.waitForIdle()

            assertThat(launchedIntents).isEmpty()
            assertThat(viewModel.uiState.value.pendingPlaceShare).isNull()
            assertThat(viewModel.uiState.value.placeCard?.title).isEqualTo("Thumsee Spring")
            composeRule.onNodeWithTag(OpenHikesTestTags.PLACE_SHARE_ERROR_DIALOG).assertIsDisplayed()

            // Recreating does not open a second chooser.
            hostKey = 1
            composeRule.waitForIdle()
            assertThat(launchedIntents).isEmpty()
            composeRule.onNodeWithTag(OpenHikesTestTags.PLACE_SHARE_ERROR_DIALOG).assertIsDisplayed()

            // Dismiss and retry with SecurityException (denied launch).
            composeRule.onNodeWithText("OK").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(OpenHikesTestTags.PLACE_SHARE_ERROR_DIALOG).assertDoesNotExist()

            failureToThrow = SecurityException("denied")
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_SHARE).performClick()
            composeRule.waitForIdle()
            assertThat(launchedIntents).isEmpty()
            assertThat(viewModel.uiState.value.placeCard?.title).isEqualTo("Thumsee Spring")
            composeRule.onNodeWithTag(OpenHikesTestTags.PLACE_SHARE_ERROR_DIALOG).assertIsDisplayed()

            // Dismiss and retry with success; verify the chooser Intent payload.
            composeRule.onNodeWithText("OK").performClick()
            composeRule.waitForIdle()
            failureToThrow = null
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_SHARE).performClick()
            composeRule.waitForIdle()

            assertPlaceShareChooser(launchedIntents.single())
            assertThat(viewModel.uiState.value.pendingPlaceShare).isNull()
            assertThat(viewModel.uiState.value.showPlaceShareFailure).isFalse()
            assertThat(viewModel.uiState.value.placeCard?.title).isEqualTo("Thumsee Spring")
            composeRule.onNodeWithTag(OpenHikesTestTags.PLACE_SHARE_ERROR_DIALOG).assertDoesNotExist()

            // Recreating after success does not open a second chooser.
            hostKey = 2
            composeRule.waitForIdle()
            assertThat(launchedIntents).hasSize(1)
        }

    private fun assertPlaceShareChooser(chooser: Intent) {
        assertThat(chooser.action).isEqualTo(Intent.ACTION_CHOOSER)
        val send = checkNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertThat(send.action).isEqualTo(Intent.ACTION_SEND)
        assertThat(send.type).isEqualTo("text/plain")
        assertThat(send.getStringExtra(Intent.EXTRA_SUBJECT)).isEqualTo("Thumsee Spring")
        val body = checkNotNull(send.getStringExtra(Intent.EXTRA_TEXT))
        assertThat(body).contains("Thumsee Spring")
        assertThat(body).contains("47.72100")
        assertThat(body).contains("12.83000")
        assertThat(body).contains("https://www.openstreetmap.org/")
    }

    private fun host(viewModel: TrailMakerViewModel) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                key(hostKey) {
                    TrailMakerRoute(
                        onBack = {},
                        onSaved = {},
                        viewModel = viewModel,
                        openPlaceShareSheet = { context: Context, title: String, body: String, chooserTitle ->
                            PhotoShareSheet.openText(
                                context = context,
                                text = body,
                                chooserTitle = chooserTitle,
                                subject = title,
                                startActivity = { intent ->
                                    failureToThrow?.let { throw it }
                                    launchedIntents += intent
                                }
                            )
                        }
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun TestScope.trailMakerWithPlaceCard(): TrailMakerViewModel {
        val waypoint = TrailWaypoint.at(
            coordinate = GeoCoordinate(47.7210, 12.8300),
            name = "Thumsee Spring",
            id = "wp-1"
        )
        val appScope = CoroutineScope(SupervisorJob() + testDispatcher)
        val overlayState = TrailDraftOverlayState()
        val viewModel = TrailMakerViewModel(
            trailDraftRepository = FakeTrailDraftRepository(
                initialDraft = StoredTrailDraft(waypoints = listOf(waypoint))
            ),
            hikeRepository = FakeHikeRepository(),
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            trailLegRouter = FakeTrailLegRouter(),
            trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
            trailGraphCoverage = FakeTrailGraphCoverage(),
            routeElevationSource = FakeRouteElevationSource(isAvailable = false),
            stopPlaceSearchSource = FakeStopPlaceSearchSource(),
            trailStopGround = FakeTrailStopGround(),
            stopWords = EnglishTrailStopWords,
            locationFeed = FakeLocationFeed(),
            clock = TestClock(1_780_000_000_000L),
            mapClaimCoordinator = MapClaimCoordinator(),
            trailDraftOverlayState = overlayState,
            draftWriteCoordinator = TrailDraftWriteCoordinator(appScope),
            placeSources = dormantPlaceSources(),
            defaultDispatcher = testDispatcher
        )
        advanceUntilIdle()
        overlayState.interactionHandler?.onTapStopPin(waypoint.id)
        advanceUntilIdle()
        return viewModel
    }
}
