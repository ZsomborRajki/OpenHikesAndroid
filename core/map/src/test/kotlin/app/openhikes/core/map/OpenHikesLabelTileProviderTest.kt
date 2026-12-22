package app.openhikes.core.map

import app.openhikes.core.common.vectortile.MapboxVectorTile
import app.openhikes.core.common.vectortile.MvtFeature
import app.openhikes.core.common.vectortile.MvtGeometryType
import app.openhikes.core.common.vectortile.MvtLayer
import app.openhikes.core.common.vectortile.MvtValue
import app.openhikes.core.common.vectortile.OpenHikesLabelTileComposer
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.TileNetworkPolicy
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.compose.sources.TileCoordinate
import org.maplibre.compose.sources.VectorTileProvider
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Formats with ICU, which a plain JVM test does not have.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OpenHikesLabelTileProviderTest {
    private val basemap = MapboxVectorTile.encode(
        MapboxVectorTile(
            mapOf(
                "pois" to MvtLayer(
                    name = "pois",
                    features = listOf(
                        MvtFeature(
                            type = MvtGeometryType.POINT,
                            properties = mapOf(
                                "kind" to MvtValue.Text("peak"),
                                "name" to MvtValue.Text("Jungfrau"),
                                "name:ru" to MvtValue.Text("Юнгфрау"),
                                "name:ja" to MvtValue.Text("ユングフラウ"),
                                "elevation" to MvtValue.IntNum(4158)
                            ),
                            geometry = intArrayOf(9, 200, 200)
                        )
                    )
                )
            )
        )
    )

    @Test
    fun writesTheAppLanguagesNameAndTheHeightInTheHikersUnitsEvenWithoutExtras() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val failingExtras = VectorTileProvider { throw TileUnavailableException("offline") }

        suspend fun label(spec: OpenHikesLabelSpec): String {
            val provider = OpenHikesLabelTileProviderFactory(OfflinePolicy, dispatcher).create(
                basemapProvider = { basemap },
                extrasProvider = failingExtras,
                extrasMinZoom = 4,
                extrasMaxZoom = 14,
                spec = spec
            )
            val bytes = provider.loadTile(TileCoordinate(zoomLevel = 14, x = 8550, y = 5790))
            val layer = MapboxVectorTile.decode(bytes).layers.getValue(OpenHikesLabelTileComposer.OUTPUT_LAYER)
            return layer.features.single().string(OpenHikesLabelTileComposer.PROP_LABEL)!!
        }

        // Russian groups thousands with a no-break space, whichever one the locale data uses, and writes
        // meters in its own script.
        val russian = label(OpenHikesLabelSpec("ru", DistanceUnit.METRIC, Locale.forLanguageTag("ru")))
        assertThat(russian.replace('\u202F', ' ').replace('\u00A0', ' ')).isEqualTo("Юнгфрау\n4 158 м")
        assertThat(label(OpenHikesLabelSpec("en", DistanceUnit.IMPERIAL, Locale.US)))
            .isEqualTo("Jungfrau\n13,642 ft")
        assertThat(label(OpenHikesLabelSpec("de", DistanceUnit.METRIC, Locale.GERMAN)))
            .isEqualTo("Jungfrau\n4.158 m")
        assertThat(label(OpenHikesLabelSpec("ja", DistanceUnit.METRIC, Locale.JAPAN)))
            .isEqualTo("ユングフラウ\n4,158 m")
    }

    private object OfflinePolicy : TileNetworkPolicy {
        override val conditions = MutableStateFlow(TileNetworkConditions(isOnline = false))
        override val allowsInteractiveRequests = MutableStateFlow(false)
        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, conditions.value)
    }
}
