package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.currentCompositionLocalContext
import androidx.compose.ui.test.junit4.v2.createComposeRule
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.OpenHikesVectorPaletteId
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.lang.reflect.Proxy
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
import org.maplibre.compose.sources.VectorTileProvider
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
        val providers = tileProvidersOf {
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
        assertThat(providers).hasSize(SOURCES)
        return providers.map { FakeVectorSource(scope, it) }
    }

    /**
     * The tile providers of the sources [content] adds to a map's style. MapLibre Compose composes a
     * style only for a map with an engine, so this calls its composition directly, over a style that
     * holds nothing; it is internal to the library, hence by name.
     */
    private fun tileProvidersOf(content: @Composable () -> Unit): List<VectorTileProvider> {
        val binding = Class.forName("$STYLE.StyleBinding")
        val emptyStyle = Proxy.newProxyInstance(binding.classLoader, arrayOf(binding)) { _, method, _ ->
            when (method.name) {
                "isLoaded" -> true
                "getBaseSources" -> emptyMap<String, Any>()
                "getBaseLayers" -> emptyList<Any>()
                "getAnimatorDurationScale" -> 1f
                else -> null
            }
        }
        val compose = Class.forName("$STYLE.RememberStyleCompositionKt").declaredMethods
            .single { it.name == "rememberStyleComposition" }
        val ignoreRevision: suspend (Any, Any) -> Unit = { _, _ -> }
        var style: State<*>? = null
        composeRule.setContent {
            style = compose.invoke(
                null, content, emptyStyle, emptySet<String>(), emptySet<String>(),
                currentCompositionLocalContext, ignoreRevision, currentComposer, 0, 0
            ) as State<*>
        }
        composeRule.waitForIdle()
        val snapshot = checkNotNull(style?.value) { "The style was not composed" }
        return snapshot.read<List<Any>>("getSources")
            .filter { it.javaClass.simpleName == "CustomVector" }
            .map { it.read<VectorTileProvider>("getProvider") }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> Any.read(getter: String): T = javaClass.getMethod(getter).invoke(this) as T

    private companion object {
        const val STYLE = "org.maplibre.compose.style"

        /** Basemap, extras, names, paths and water. */
        const val SOURCES = 5
    }
}
