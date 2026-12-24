package app.openhikes.feature.trailmaker

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailStopRole
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.FakeTrailLegRouter
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeStopPlaceSearchSource
import app.openhikes.core.testing.android.FakeTrailDraftRepository
import app.openhikes.core.testing.android.FakeTrailGraphCoverage
import app.openhikes.core.testing.android.FakeTrailStopGround
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** *My Location* in a stop search left open while the hiker is in another app, which ends its lookup. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailMakerMyLocationReturnTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val endedByLeaving = CompletableDeferred<GeoCoordinate?>()
    private val locationFeed = FakeLocationFeed().apply { currentCoordinateProvider = { endedByLeaving.await() } }
    private val viewModel by lazy { createViewModel() }

    @After
    fun tearDown() {
        writeScope.cancel()
    }

    @Test
    fun aSearchStillWithoutAPositionLooksAgainOnTheReturnAndOneWithItDoesNot() {
        openStopSearch()
        assertThat(locationFeed.currentCoordinateRequestCount).isEqualTo(1)

        moveTo(Lifecycle.State.CREATED)
        endedByLeaving.complete(null)
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(viewModel.stopSearch.value?.myLocationAvailable).isFalse()
        assertThat(locationFeed.currentCoordinateRequestCount).isEqualTo(1)

        locationFeed.currentCoordinateProvider = { GeoCoordinate(47.7200, 12.8200) }
        moveTo(Lifecycle.State.RESUMED)
        assertThat(viewModel.stopSearch.value?.myLocationAvailable).isTrue()
        assertThat(locationFeed.currentCoordinateRequestCount).isEqualTo(2)

        moveTo(Lifecycle.State.CREATED)
        moveTo(Lifecycle.State.RESUMED)
        assertThat(locationFeed.currentCoordinateRequestCount).isEqualTo(2)
    }

    private fun openStopSearch() {
        composeRule.setContent { TrailMakerRoute(onBack = {}, onSaved = {}, viewModel = viewModel) }
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            shadowOf(Looper.getMainLooper()).idle()
            viewModel.uiState.value.isEditingEnabled
        }
        composeRule.runOnIdle {
            viewModel.onAction(TrailMakerAction.OpenStopSearch(TrailStopSearchTarget.Open(TrailStopRole.Start)))
        }
        composeRule.waitForIdle()
    }

    private fun moveTo(state: Lifecycle.State) {
        composeRule.activityRule.scenario.moveToState(state)
        // The screen's collecting stops and starts on Compose's clock, the view model's work on the looper.
        composeRule.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun createViewModel() = TrailMakerViewModel(
        trailDraftRepository = FakeTrailDraftRepository(),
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
        locationFeed = locationFeed,
        clock = TestClock(1_780_000_000_000L),
        mapClaimCoordinator = MapClaimCoordinator(),
        trailDraftOverlayState = TrailDraftOverlayState(),
        draftWriteCoordinator = TrailDraftWriteCoordinator(writeScope),
        placeSources = dormantPlaceSources(),
        defaultDispatcher = Dispatchers.Main
    )

    private companion object {
        const val TIMEOUT_MILLIS = 5_000L
    }
}
