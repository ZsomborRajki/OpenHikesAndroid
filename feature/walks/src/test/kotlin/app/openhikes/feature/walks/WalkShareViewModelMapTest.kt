package app.openhikes.feature.walks

import android.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import app.cash.turbine.test
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapAttribution
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WalkShareBoxStyle
import app.openhikes.core.model.WalkShareFormat
import app.openhikes.core.model.WalkShareMapCredit
import app.openhikes.core.model.WalkShareMapLook
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareWidget
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeProEntitlementRepository
import app.openhikes.core.testing.android.FakeTrailMapPictureRenderer
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WalkShareViewModelMapTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun aRealMapIsDrawnUnderTheLineAndItsCreditGoesWithTheCard() = runTest {
        val hikeId = HikeId("h-real")
        val repo = seedWalkShareRepository(hikeId = hikeId, walkId = "w-real")
        val maps = FakeTrailMapPictureRenderer().apply { drawsMaps = true }
        val exporter = FakeWalkShareExporter()
        val settings = FakeUserSettingsRepository(UserSettings(mapStyleId = MapStyleId.OPENHIKES_DARK))
        val viewModel = mainDispatcherRule.createWalkShareViewModel(
            hikeId,
            "w-real",
            repo,
            settings,
            exporter,
            mapRenderer = maps,
            // OpenHikes Dark is a Pro map: this hiker subscribes.
            proEntitlementRepository = FakeProEntitlementRepository(FakeProEntitlementRepository.subscribed())
        )

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val opened = expectMostRecentItem()
            assertThat(opened.pictureSource).isEqualTo(WalkSharePictureSource.Map)
            assertThat(opened.mapCredit).isEqualTo(WalkShareMapCredit.text(maps.attribution))
            assertThat(opened.pictureSize).isEqualTo(WalkShareSize(1080.0, 1920.0))
            // A corner far from the trail is the map's own ground, in the hiker's dark look.
            val corner = opened.picture!!.asAndroidBitmap().getPixel(2, 1917)
            val dark = FakeTrailMapPictureRenderer.DARK_GROUND
            assertThat(abs(Color.red(corner) - Color.red(dark))).isAtMost(8)
            assertThat(abs(Color.green(corner) - Color.green(dark))).isAtMost(8)
            assertThat(abs(Color.blue(corner) - Color.blue(dark))).isAtMost(8)
            val request = maps.requests.single()
            assertThat(request.look).isEqualTo(WalkShareMapLook.DARK)
            assertThat(request.pixelWidth to request.pixelHeight).isEqualTo(1080 to 1920)

            viewModel.onAction(WalkShareAction.ShareCard)
            advanceUntilIdle()
            assertThat(exporter.lastRequest?.mapCredit).isEqualTo(WalkShareMapCredit.text(maps.attribution))
            assertThat(exporter.lastRequest?.showsRoute).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aDarkMapProNoLongerUnlocksIsSharedInTheFreeMapsLook() = runTest {
        val hikeId = HikeId("h-lapsed")
        val repo = seedWalkShareRepository(hikeId = hikeId, walkId = "w-lapsed")
        val maps = FakeTrailMapPictureRenderer().apply { drawsMaps = true }
        val viewModel = mainDispatcherRule.createWalkShareViewModel(
            hikeId,
            "w-lapsed",
            repo,
            FakeUserSettingsRepository(UserSettings(mapStyleId = MapStyleId.OPENHIKES_DARK)),
            FakeWalkShareExporter(),
            mapRenderer = maps,
            proEntitlementRepository = FakeProEntitlementRepository(FakeProEntitlementRepository.notSubscribed())
        )

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().pictureSource).isEqualTo(WalkSharePictureSource.Map)
            assertThat(maps.requests.single().look).isEqualTo(WalkShareMapLook.LIGHT)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun withNoMapInTimeTheCardSettlesForTheLineWithoutAnError() = runTest {
        val hikeId = HikeId("h-slow")
        val repo = seedWalkShareRepository(hikeId = hikeId, walkId = "w-slow")
        val maps = FakeTrailMapPictureRenderer().apply {
            drawsMaps = true
            neverAnswers = true
        }
        val viewModel = mainDispatcherRule.createWalkShareViewModel(
            hikeId,
            "w-slow",
            repo,
            FakeUserSettingsRepository(),
            FakeWalkShareExporter(),
            mapRenderer = maps
        )

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val opened = expectMostRecentItem()
            assertThat(opened.pictureSource).isEqualTo(WalkSharePictureSource.Map)
            assertThat(opened.picture).isNotNull()
            assertThat(opened.mapCredit).isNull()
            assertThat(opened.photoLoadFailed).isFalse()
            assertThat(opened.canShare).isTrue()
            assertThat(maps.cancellations).isEqualTo(1)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aSlowMapShowsTheLineMeanwhileAndTakesItsPlaceWhenItComes() = runTest {
        val hikeId = HikeId("h-late")
        val repo = seedWalkShareRepository(hikeId = hikeId, walkId = "w-late")
        val gate = CompletableDeferred<Unit>()
        val maps = FakeTrailMapPictureRenderer().apply {
            drawsMaps = true
            this.gate = gate
        }
        val exporter = FakeWalkShareExporter()
        val viewModel = mainDispatcherRule.createWalkShareViewModel(
            hikeId,
            "w-late",
            repo,
            FakeUserSettingsRepository(),
            exporter,
            mapRenderer = maps
        )

        viewModel.uiState.test {
            awaitItem()
            runCurrent()
            // Within the first limit the card waits, with the strip turning.
            assertThat(expectMostRecentItem().picture).isNull()
            advanceTimeBy(WalkShareViewModel.MAP_TIME_LIMIT_MILLIS + 1)
            runCurrent()
            val meanwhile = expectMostRecentItem()
            assertThat(meanwhile.picture).isNotNull()
            assertThat(meanwhile.mapCredit).isNull()
            assertThat(meanwhile.loadingSource).isEqualTo(WalkSharePictureSource.Map)
            assertThat(meanwhile.photoLoadFailed).isFalse()
            assertThat(meanwhile.canShare).isTrue()

            // A card shared now goes out as the one shown: the line, with no map credit.
            viewModel.onAction(WalkShareAction.ShareCard)
            runCurrent()
            assertThat(exporter.lastRequest?.mapCredit).isNull()
            assertThat(exporter.lastRequest?.photo).isSameInstanceAs(meanwhile.picture!!.asAndroidBitmap())

            gate.complete(Unit)
            advanceUntilIdle()
            val late = expectMostRecentItem()
            assertThat(late.mapCredit).isEqualTo(WalkShareMapCredit.text(maps.attribution))
            assertThat(late.loadingSource).isNull()
            assertThat(late.pictureSource).isEqualTo(WalkSharePictureSource.Map)
            assertThat(maps.requests).hasSize(1)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun theCreditNamesWhatTheMapPictureDraws() = runTest {
        val hikeId = HikeId("h-credit")
        val repo = seedWalkShareRepository(hikeId = hikeId, walkId = "w-credit")
        val maps = FakeTrailMapPictureRenderer().apply {
            drawsMaps = true
            attribution = MapAttribution.forOpenHikesTerrain(showsHikingRoutes = true)
        }
        val viewModel = mainDispatcherRule.createWalkShareViewModel(
            hikeId,
            "w-credit",
            repo,
            FakeUserSettingsRepository(),
            FakeWalkShareExporter(),
            mapRenderer = maps
        )

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val credit = expectMostRecentItem().mapCredit.orEmpty()
            assertThat(credit.lines()).hasSize(4)
            assertThat(credit).contains("Copernicus")
            assertThat(credit).contains("Waymarked Trails")
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aMapIsDrawnOncePerShapeWhileTheEditorIsOpen() = runTest {
        val hikeId = HikeId("h-once")
        val repo = seedWalkShareRepository(hikeId = hikeId, walkId = "w-once")
        val maps = FakeTrailMapPictureRenderer().apply { drawsMaps = true }
        val viewModel = mainDispatcherRule.createWalkShareViewModel(
            hikeId,
            "w-once",
            repo,
            FakeUserSettingsRepository(),
            FakeWalkShareExporter(),
            mapRenderer = maps
        )

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            assertThat(maps.requests).hasSize(1)

            // A photograph and back, and a box moved and restyled: the same map, not drawn again.
            viewModel.onAction(WalkShareAction.SelectLibraryBytes(sampleJpegBytes()))
            advanceUntilIdle()
            viewModel.onAction(WalkShareAction.ShowMap)
            viewModel.onAction(WalkShareAction.SetBoxStyle(WalkShareWidget.STATS, WalkShareBoxStyle.BARE))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().mapCredit).isEqualTo(WalkShareMapCredit.text(maps.attribution))
            assertThat(maps.requests).hasSize(1)

            // A new shape needs a map of its own; going back to the first does not.
            viewModel.onAction(WalkShareAction.SetFormat(WalkShareFormat.SQUARE))
            advanceUntilIdle()
            viewModel.onAction(WalkShareAction.SetFormat(WalkShareFormat.STORY))
            advanceUntilIdle()
            assertThat(maps.requests.map { it.pixelHeight }).containsExactly(1920, 1080).inOrder()
            assertThat(expectMostRecentItem().pictureSize).isEqualTo(WalkShareSize(1080.0, 1920.0))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun leavingTheEditorCancelsAMapBeingDrawn() = runTest {
        val hikeId = HikeId("h-leave")
        val repo = seedWalkShareRepository(hikeId = hikeId, walkId = "w-leave")
        val maps = FakeTrailMapPictureRenderer().apply {
            drawsMaps = true
            gate = CompletableDeferred()
        }
        val store = ViewModelStore()
        val viewModel = ViewModelProvider(
            store,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    mainDispatcherRule.createWalkShareViewModel(
                        hikeId,
                        "w-leave",
                        repo,
                        FakeUserSettingsRepository(),
                        FakeWalkShareExporter(),
                        mapRenderer = maps
                    ) as T
            }
        )[WalkShareViewModel::class.java]

        viewModel.uiState.test {
            awaitItem()
            // Within the time limit: the map is still being drawn when the hiker leaves.
            runCurrent()
            assertThat(maps.requests).hasSize(1)
            assertThat(maps.cancellations).isEqualTo(0)
            assertThat(expectMostRecentItem().picture).isNull()
            cancelAndIgnoreRemainingEvents()
        }
        store.clear()
        runCurrent()
        assertThat(maps.cancellations).isEqualTo(1)
    }
}
