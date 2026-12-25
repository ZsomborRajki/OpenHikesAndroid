package app.openhikes.core.map

import androidx.compose.ui.test.junit4.v2.createComposeRule
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.OpenHikesVectorPaletteId
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.maplibre.compose.sources.TileCoordinate
import org.robolectric.RobolectricTestRunner

/**
 * What the OpenHikes map's own layers ([OpenHikesVectorBaseLayers]) hand MapLibre to load their tiles
 * from: that every one of their sources asks again after a fault on the live map, and none does for a
 * picture. The other tests of the retries wrap the providers themselves, and would not see a source
 * that was left without.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class OpenHikesVectorTileSourcesRetryTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val folder = TemporaryFolder()

    private val scope = TestScope()
    private val tile = TileCoordinate(zoomLevel = 14, x = 8_550, y = 5_800)

    @After
    fun tearDown() {
        scope.backgroundScope.cancel()
    }

    @Test
    fun everySourceOfTheLiveMapDrawsItsTileOnceTheServerAnswersAgain() {
        val fault = MapTileFault(scope, folder.root)
        val sources = sourcesOf(fault, fault.retries)
        fault.answer = { throw IOException("Connection refused") }
        sources.forEach { it.show(tile) }
        scope.testScheduler.advanceTimeBy(10.seconds)
        assertThat(sources.map { it.waiting }).containsExactlyElementsIn(List(SOURCES) { setOf(tile) })

        fault.answer = { MapTileFault.OK }
        scope.testScheduler.advanceTimeBy(1.minutes)

        assertThat(sources.map { it.drawn }).containsExactlyElementsIn(List(SOURCES) { setOf(tile) })
    }

    @Test
    fun everySourceOfAPictureHearsAtOnceThatItsTileFailed() {
        val fault = MapTileFault(scope, folder.root)
        val sources = sourcesOf(fault, retries = null)
        fault.answer = { MapTileFault.SERVER_ERROR }

        sources.forEach { it.show(tile) }
        scope.testScheduler.runCurrent()

        assertThat(sources.map { it.failed }).containsExactlyElementsIn(List(SOURCES) { setOf(tile) })
    }

    private fun sourcesOf(fault: MapTileFault, retries: LiveMapTileRetries?): List<FakeVectorSource> {
        val dispatcher = StandardTestDispatcher(scope.testScheduler)
        val spec = OpenHikesVectorSourceSpec(
            archiveRevision = 1L,
            onlineRecoveryGeneration = 0L,
            activeBasemapArchive = "planet",
            activeExtrasArchive = "extras",
            basemapMaxZoom = 15,
            extrasMaxZoom = 15
        )
        val sources = composeRule.vectorSourcesOf {
            OpenHikesVectorBaseLayers(
                paletteId = OpenHikesVectorPaletteId.CARTO_LIGHT,
                reliefStyle = null,
                distanceUnit = DistanceUnit.METRIC,
                basemapProvider = fault.basemap,
                extrasProvider = fault.extras,
                contourTileProviderFactory = fault.contours(),
                waterTileProviderFactory = OpenHikesWaterTileProviderFactory(fault.policy, dispatcher),
                labelTileProviderFactory = OpenHikesLabelTileProviderFactory(fault.policy, dispatcher),
                pathTileProviderFactory = OpenHikesPathTileProviderFactory(fault.policy, dispatcher),
                sourceSpec = spec,
                retries = retries
            )
        }
        val current = sources()
        assertThat(current).hasSize(SOURCES)
        return current.map { FakeVectorSource(scope, it.provider) }
    }

    private companion object {
        /** Basemap, extras, names, paths and water. */
        const val SOURCES = 5
    }
}
