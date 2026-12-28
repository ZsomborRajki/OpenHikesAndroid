package app.openhikes.feature.map

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.openhikes.core.location.LocationPermissionStatus
import app.openhikes.core.map.MapBasemapCoordinator
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapStylePreviewProvider
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapStyle
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.TilePreviewFrame
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeMapNetworkPolicy
import app.openhikes.core.testing.android.FakeMapStylePreviewProvider
import app.openhikes.core.testing.android.FakeMapTileRefusals
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Which maps the cards of Map Modes are drawn from, and over what ground. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class MapModesPreviewsTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val location = FakeLocationFeed()
    private val previews = FakeMapStylePreviewProvider()

    @Test
    fun everyCardIsDrawnFromItsOwnMapAroundTheHiker() = runTest {
        location.lastKnownCoordinateOverride = GRINDELWALD
        previews.previewsByStyleId = MapStyleCatalog.all.associate { it.id to picture() }

        val viewModel = openMapModes()

        val here = TilePreviewFrame.around(GRINDELWALD)
        assertThat(previews.requests).containsExactlyElementsIn(MapStyleCatalog.all.map { it.id to here })
        assertThat(viewModel.previews.value).isEqualTo(previews.previewsByStyleId)
    }

    @Test
    fun returningInAnotherTownDropsEveryPictureThatCannotBeRedrawn() = runTest {
        val viewModel = leaveWithAllPictures(GRINDELWALD)
        location.lastKnownCoordinateOverride = LAST_WEEK
        previews.previewsByStyleId = mapOf(MapStyleId.OPENHIKES to picture())

        show(viewModel)
        runCurrent()

        assertThat(previews.requests.last().second).isEqualTo(TilePreviewFrame.around(LAST_WEEK))
        assertThat(viewModel.previews.value).isEqualTo(previews.previewsByStyleId)
    }

    @Test
    fun returningWithoutAPositionDropsEvenTheRasterPictureFromAnotherTown() = runTest {
        val viewModel = leaveWithAllPictures(GRINDELWALD)
        location.lastKnownCoordinateOverride = null
        previews.previewsByStyleId = emptyMap()

        show(viewModel)
        runCurrent()

        assertThat(previews.requests.last()).isEqualTo(MapStyleId.OSM_RASTER to TilePreviewFrame.around(null))
        assertThat(viewModel.previews.value).isEmpty()
    }

    @Test
    fun returningWithoutLocationDropsVectorPicturesEvenInTheFallbackValley() = runTest {
        val viewModel = leaveWithAllPictures(TilePreviewFrame.FALLBACK_COORDINATE)
        val raster = viewModel.previews.value.getValue(MapStyleId.OSM_RASTER)
        location.setPermission(LocationPermissionStatus.DENIED)
        previews.previewsByStyleId = emptyMap()

        show(viewModel)
        runCurrent()

        assertThat(viewModel.previews.value).containsExactly(MapStyleId.OSM_RASTER, raster)
    }

    @Test
    fun returningWithinTheSameFrameKeepsPicturesWhenDrawingFails() = runTest {
        val viewModel = leaveWithAllPictures(GRINDELWALD)
        val pictures = viewModel.previews.value
        location.lastKnownCoordinateOverride = TilePreviewFrame.around(GRINDELWALD).center
        previews.previewsByStyleId = emptyMap()

        show(viewModel)
        runCurrent()

        assertThat(viewModel.previews.value).isEqualTo(pictures)
    }

    private fun TestScope.leaveWithAllPictures(position: GeoCoordinate): MapModesViewModel {
        location.lastKnownCoordinateOverride = position
        previews.previewsByStyleId = MapStyleCatalog.all.associate { it.id to picture() }
        val viewModel = mapModes()
        val screen = show(viewModel)
        runCurrent()
        assertThat(viewModel.previews.value).isEqualTo(previews.previewsByStyleId)
        screen.cancel()
        runCurrent()
        return viewModel
    }

    @Test
    fun whileTheAppMayNotReadLocationTheCardsStayAsTheyWere() = runTest {
        location.lastKnownCoordinateOverride = GRINDELWALD
        location.setPermission(LocationPermissionStatus.DENIED)

        openMapModes()

        val valley = TilePreviewFrame.around(TilePreviewFrame.FALLBACK_COORDINATE)
        assertThat(previews.requests).containsExactly(MapStyleId.OSM_RASTER to valley)
    }

    @Test
    fun nothingIsDrawnForGroundItIsAboutToLeaveWhileThePositionIsRead() = runTest {
        val fix = CompletableDeferred<GeoCoordinate?>()
        location.currentCoordinateProvider = { fix.await() }

        location.lastKnownCoordinateOverride = LAST_WEEK
        location.lastKnownIsFresh = false

        show(mapModes())
        runCurrent()
        assertThat(previews.requests).isEmpty()

        fix.complete(GRINDELWALD)
        runCurrent()
        assertThat(previews.requests.map { it.second }.toSet()).containsExactly(TilePreviewFrame.around(GRINDELWALD))
    }

    @Test
    fun theLastPlaceKnownStandsInForAPositionThatDoesNotCome() = runTest {
        location.currentCoordinateProvider = { awaitCancellation() }
        location.lastKnownCoordinateOverride = LAST_WEEK
        location.lastKnownIsFresh = false

        openMapModes()

        assertThat(previews.requests.map { it.second }.toSet()).containsExactly(TilePreviewFrame.around(LAST_WEEK))
    }

    @Test
    fun lastKnownPositionLoadsOnlyAfterTheViewerReturns() = runTest {
        location.lastKnownCoordinateOverride = LAST_WEEK
        location.lastKnownIsFresh = false

        leaveDuringLookupAndReturn()

        val frame = TilePreviewFrame.around(LAST_WEEK)
        assertThat(previews.requests).containsExactlyElementsIn(MapStyleCatalog.all.map { it.id to frame })
    }

    @Test
    fun fallbackValleyLoadsOnlyAfterTheViewerReturns() = runTest {
        leaveDuringLookupAndReturn()

        val valley = TilePreviewFrame.around(TilePreviewFrame.FALLBACK_COORDINATE)
        assertThat(previews.requests).containsExactly(MapStyleId.OSM_RASTER to valley)
    }

    @Test
    fun cardsQueuedByAFreshFixAreSkippedWhenTheViewerLeavesBeforeTheyRun() = runTest {
        val fix = CompletableDeferred<GeoCoordinate?>()
        location.currentCoordinateProvider = { fix.await() }
        val screen = show(mapModes())
        runCurrent()

        fix.complete(GRINDELWALD)
        screen.cancel()
        runCurrent()

        assertThat(previews.requests).isEmpty()
    }

    @Test
    fun leavingOneOfTwoViewersKeepsTheSharedLookupRunning() = runTest {
        val fix = CompletableDeferred<GeoCoordinate?>()
        location.currentCoordinateProvider = { fix.await() }
        val viewModel = mapModes()
        val first = show(viewModel)
        show(viewModel)
        runCurrent()

        first.cancel()
        fix.complete(GRINDELWALD)
        runCurrent()

        assertThat(location.currentCoordinateRequestCount).isEqualTo(1)
        val frame = TilePreviewFrame.around(GRINDELWALD)
        assertThat(previews.requests).containsExactlyElementsIn(MapStyleCatalog.all.map { it.id to frame })
    }

    private fun TestScope.leaveDuringLookupAndReturn() {
        val fix = CompletableDeferred<GeoCoordinate?>()
        location.currentCoordinateProvider = { fix.await() }
        val viewModel = mapModes()
        val screen = show(viewModel)
        runCurrent()
        assertThat(location.currentCoordinateRequestCount).isEqualTo(1)

        screen.cancel()
        // The fix can arrive before the dispatcher has processed the last viewer leaving.
        fix.complete(null)
        runCurrent()
        assertThat(previews.requests).isEmpty()

        show(viewModel)
        runCurrent()
        assertThat(location.currentCoordinateRequestCount).isEqualTo(2)
    }

    /** The cards are drawn one after another, so most of them wait for their turn for a while. */
    @Test
    fun aCardStillWaitingForItsTurnIsNotDrawnOnceMapModesHasLeftTheScreen() = runTest {
        location.lastKnownCoordinateOverride = GRINDELWALD
        val turn = CompletableDeferred<Unit>()
        val drawn = mutableListOf<String>()
        val viewModel = mapModes(
            previewProvider = object : MapStylePreviewProvider {
                override suspend fun loadPreview(style: MapStyle, frame: TilePreviewFrame): ImageBitmap {
                    turn.await()
                    drawn += style.id
                    return picture()
                }
            }
        )
        val screen = show(viewModel)
        runCurrent()

        screen.cancel()
        advanceTimeBy(STOP_TIMEOUT_MILLIS + 1)
        turn.complete(Unit)
        runCurrent()
        assertThat(drawn).isEmpty()

        show(viewModel)
        runCurrent()
        assertThat(drawn).containsExactlyElementsIn(MapStyleCatalog.all.map { it.id })
    }

    @Test
    fun aCardWhoseMapCannotBeDrawnHasNoPicture() = runTest {
        location.lastKnownCoordinateOverride = GRINDELWALD
        previews.previewsByStyleId = mapOf(MapStyleId.OPENHIKES to picture())

        assertThat(openMapModes().previews.value.keys).containsExactly(MapStyleId.OPENHIKES)
    }

    private fun TestScope.openMapModes(): MapModesViewModel = mapModes().also {
        show(it)
        // The screen's own collecting is background work, which advanceUntilIdle alone does not start.
        runCurrent()
        advanceUntilIdle()
    }

    /** Stands in for the screen, which collects the cards while it is on screen. */
    private fun TestScope.show(viewModel: MapModesViewModel): Job =
        backgroundScope.launch(mainDispatcherRule.testDispatcher) { viewModel.previews.collect {} }

    private fun TestScope.mapModes(previewProvider: MapStylePreviewProvider = previews): MapModesViewModel {
        val offlineCountries = FakeOfflineCountryRepository()
        return MapModesViewModel(
            userSettingsRepository = FakeUserSettingsRepository(),
            offlineCountryRepository = offlineCountries,
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            previewProvider = previewProvider,
            locationFeed = location,
            basemapCoordinator = MapBasemapCoordinator(
                userSettingsRepository = FakeUserSettingsRepository(),
                offlineCountryRepository = offlineCountries,
                mapNetworkPolicy = FakeMapNetworkPolicy(),
                mapCameraTracker = MapCameraTracker(),
                tileRefusals = FakeMapTileRefusals(),
                scope = backgroundScope,
                defaultDispatcher = mainDispatcherRule.testDispatcher
            ),
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )
    }

    private fun picture() = Bitmap.createBitmap(1, 1, Bitmap.Config.RGB_565).asImageBitmap()

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
        val GRINDELWALD = GeoCoordinate(latitude = 46.6242, longitude = 8.0414)
        val LAST_WEEK = GeoCoordinate(latitude = 47.4979, longitude = 19.0402)
    }
}
