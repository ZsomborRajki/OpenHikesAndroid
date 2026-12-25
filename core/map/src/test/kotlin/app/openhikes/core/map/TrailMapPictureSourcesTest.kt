package app.openhikes.core.map

import app.openhikes.core.data.OfflineTileArchiveSource
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.WalkShareFormat
import app.openhikes.core.model.WalkShareMapTrack
import app.openhikes.core.model.WalkShareMapView
import com.google.common.truth.Truth.assertThat
import kotlin.math.floor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Test

class TrailMapPictureSourcesTest {
    /** A 3 km walk north. */
    private val view = requireNotNull(
        WalkShareMapView.around(
            WalkShareMapTrack(
                lines = listOf(listOf(GeoCoordinate(42.50, 1.55), GeoCoordinate(42.53, 1.56))),
                walked = emptyList()
            ),
            WalkShareFormat.STORY
        )
    )
    private val squares = requireNotNull(view.squares(floor(view.zoom).toInt().coerceAtMost(14)))

    private val dataSaver = TileNetworkPolicyEvaluator.evaluate(
        TileNetworkPurpose.INTERACTIVE,
        TileNetworkConditions(isOnline = true, isMetered = true, isDataSaverEnabled = true),
        false
    ).isAllowed

    @Test
    fun dataSaverOnAMeteredNetworkAllowsNoMapSquareFromTheNetwork() {
        assertThat(dataSaver).isFalse()
    }

    @Test
    fun underDataSaverWithNoDownloadedMapThereIsNoMap() {
        val spec = trailMapPictureSourceSpec(view, allowsNetwork = dataSaver, active = null, offline = Downloads())

        assertThat(spec).isNull()
    }

    @Test
    fun underDataSaverADownloadHoldingEverySquareDrawsTheMapFromItAlone() {
        val spec = trailMapPictureSourceSpec(
            view,
            allowsNetwork = dataSaver,
            active = null,
            offline = Downloads(squares.toSet())
        )

        assertThat(spec).isNotNull()
        // The downloaded maps' own zooms, with no online archive named.
        assertThat(spec?.basemapMaxZoom).isEqualTo(14)
        assertThat(spec?.activeBasemapArchive).isNull()
    }

    @Test
    fun underDataSaverADownloadMissingOneSquareDrawsNoMap() {
        val spec = trailMapPictureSourceSpec(
            view,
            allowsNetwork = dataSaver,
            active = null,
            offline = Downloads(squares.drop(1).toSet())
        )

        assertThat(spec).isNull()
    }

    @Test
    fun withNoSignalTheSameRulesHold() {
        val offline = TileNetworkPolicyEvaluator.evaluate(
            TileNetworkPurpose.INTERACTIVE,
            TileNetworkConditions(isOnline = false),
            false
        ).isAllowed

        assertThat(trailMapPictureSourceSpec(view, offline, null, Downloads())).isNull()
        assertThat(trailMapPictureSourceSpec(view, offline, null, Downloads(squares.toSet()))).isNotNull()
    }

    @Test
    fun onAnAllowedConnectionTheMapIsDrawnWithOrWithoutDownloads() {
        assertThat(trailMapPictureSourceSpec(view, allowsNetwork = true, active = null, offline = Downloads()))
            .isNotNull()
    }

    /** The ground was looked at before: it is drawn from that, at the zoom the picture needs. */
    @Test
    fun withNoDownloadTheSquaresTheDeviceHoldsDrawTheMapOnlyWhenItHasThemAll() = runTest {
        val asked = mutableListOf<TileAddress>()

        val spec = heldMapPictureSourceSpec(view, active = null, archiveRevision = 3L) { asked.add(it) }
        val oneShort = heldMapPictureSourceSpec(view, active = null, archiveRevision = 3L) { it != asked.last() }

        assertThat(spec?.archiveRevision).isEqualTo(3L)
        assertThat(asked).containsExactlyElementsIn(view.squares(floor(view.zoom).toInt().coerceAtMost(15)))
        assertThat(oneShort).isNull()
    }

    private class Downloads(private val held: Set<TileAddress> = emptySet()) : OfflineTileArchiveSource {
        override val archiveRevision: StateFlow<Long> = MutableStateFlow(1L)
        override val maximumBasemapZoom: StateFlow<Int> = MutableStateFlow(if (held.isEmpty()) 0 else 14)
        override val maximumExtrasZoom: StateFlow<Int> = MutableStateFlow(if (held.isEmpty()) 0 else 14)

        override fun readBasemapTile(address: TileAddress): ByteArray? = null

        override fun readExtrasTile(address: TileAddress): ByteArray? = null

        override fun containsTile(address: TileAddress): Boolean = address in held
    }
}
