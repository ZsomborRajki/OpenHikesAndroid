package app.openhikes.feature.map

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.openhikes.core.location.LocationPermissionStatus
import app.openhikes.core.map.MapBasemapCoordinator
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.model.GeoCoordinate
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
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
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
    fun whileTheAppMayNotReadLocationTheCardsStayAsTheyWere() = runTest {
        location.setPermission(LocationPermissionStatus.DENIED)

        openMapModes()

        val valley = TilePreviewFrame.around(TilePreviewFrame.FALLBACK_COORDINATE)
        assertThat(previews.requests).containsExactly(MapStyleId.OSM_RASTER to valley)
    }

    @Test
    fun nothingIsDrawnForGroundItIsAboutToLeaveWhileThePositionIsRead() = runTest {
        val fix = CompletableDeferred<GeoCoordinate?>()
        location.currentCoordinateProvider = { fix.await() }

        openMapModes()
        assertThat(previews.requests).isEmpty()

        fix.complete(GRINDELWALD)
        advanceUntilIdle()
        assertThat(previews.requests.map { it.second }.toSet()).containsExactly(TilePreviewFrame.around(GRINDELWALD))
    }

    @Test
    fun aCardWhoseMapCannotBeDrawnHasNoPicture() = runTest {
        location.lastKnownCoordinateOverride = GRINDELWALD
        previews.previewsByStyleId = mapOf(MapStyleId.OPENHIKES to picture())

        assertThat(openMapModes().previews.value.keys).containsExactly(MapStyleId.OPENHIKES)
    }

    private fun TestScope.openMapModes(): MapModesViewModel {
        val offlineCountries = FakeOfflineCountryRepository()
        val viewModel = MapModesViewModel(
            userSettingsRepository = FakeUserSettingsRepository(),
            offlineCountryRepository = offlineCountries,
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            previewProvider = previews,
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
        advanceUntilIdle()
        return viewModel
    }

    private fun picture() = Bitmap.createBitmap(1, 1, Bitmap.Config.RGB_565).asImageBitmap()

    private companion object {
        val GRINDELWALD = GeoCoordinate(latitude = 46.6242, longitude = 8.0414)
    }
}
