package app.openhikes.widget

import android.content.Context
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.view.allViews
import androidx.core.view.drawToBitmap
import androidx.datastore.preferences.core.emptyPreferences
import androidx.glance.ExperimentalGlanceApi
import androidx.glance.appwidget.runComposition
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.offline.OfflineCountryDigest
import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.common.vectortile.MapboxVectorTile
import app.openhikes.core.common.vectortile.MvtFeature
import app.openhikes.core.common.vectortile.MvtGeometryCodec
import app.openhikes.core.common.vectortile.MvtGeometryType
import app.openhikes.core.common.vectortile.MvtLayer
import app.openhikes.core.common.vectortile.MvtPoint
import app.openhikes.core.common.vectortile.MvtPolygon
import app.openhikes.core.common.vectortile.MvtValue
import app.openhikes.core.data.OfflineCountryArchives
import app.openhikes.core.data.WidgetSnapshotStore
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.MapAttribution
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.TileAddress
import app.openhikes.core.testing.pmtiles.PMTilesWriter
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test

/** A lake on the west half of one offline tile. Its shore must coincide with both widget lines. */
@HiltAndroidTest
@OptIn(ExperimentalTestApi::class, ExperimentalGlanceApi::class)
class TrailWidgetMapInstrumentedTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var archives: OfflineCountryArchives

    @Inject
    lateinit var store: WidgetSnapshotStore

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val tile = TileAddress(13, 4392, 2856)
    private val size = DpSize(300.dp, 240.dp)

    @Test
    fun selectedTrailAndRecordingBothDrawTheShoreUnderTheLine() = runBlocking {
        hiltRule.inject()
        composeRule.enableAccessibilityChecks()
        archives.use {
            openLake()
            val center = tile.centerCoordinate()
            val shore = listOf(
                GeoCoordinate(center.latitude - 0.003, center.longitude),
                GeoCoordinate(center.latitude + 0.003, center.longitude)
            )
            val trail = checkNotNull(TrailWidgetPreviewData.idleTrailEntry().trail)
            val selected = trail.copy(polyline = shore, pauseIndices = emptyList(), polylineDistancesMeters = null)
            store.saveSelectedTrail(selected)
            checkShore(TrailWidgetBitmapRenderer.parseTintHex(trail.tintHex))
            store.saveRecording(TrailWidgetPreviewData.activeRecordingSnapshot.copy(polyline = shore))
            checkShore(TrailWidgetBitmapRenderer.RECORDING_TINT_ARGB)
        }
    }

    private suspend fun checkShore(tint: Int) = withContext(Dispatchers.Main) {
        // Include the first Glance composition and RemoteViews inflation outside the map's own timeout.
        val views = withTimeout(60_000L) {
            TrailGlanceWidget().runComposition(context, sizes = listOf(size), state = emptyPreferences())
                .map { it.apply(context, FrameLayout(context)) }
                .first { it.showsCredits() }
        }
        val density = context.resources.displayMetrics.density
        val width = (size.width.value * density).toInt()
        val height = (size.height.value * density).toInt()
        views.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
        )
        views.layout(0, 0, width, height)
        val image = views.drawToBitmap()
        val y = image.height / 2
        val lake = image.getPixel(image.width / 4, y)
        val land = image.getPixel(image.width * 3 / 4, y)
        assertThat(Color.blue(lake) - Color.red(lake)).isGreaterThan(30)
        assertThat(Color.blue(land) - Color.red(land)).isLessThan(30)
        assertThat(image.getPixel(image.width / 2, y)).isEqualTo(tint)
    }

    private fun View.showsCredits(): Boolean =
        allViews.filterIsInstance<TextView>().any { it.text.toString() == MapAttribution.forMapPictures.compactText }

    private fun openLake() {
        val ring = listOf(MvtPoint(0, 0), MvtPoint(2048, 0), MvtPoint(2048, 4096), MvtPoint(0, 4096))
        val lake = MvtFeature(
            MvtGeometryType.POLYGON,
            mapOf("kind" to MvtValue.Text("lake")),
            MvtGeometryCodec.encodePolygons(listOf(MvtPolygon(ring)))
        )
        val bytes = MapboxVectorTile.encode(MapboxVectorTile(mapOf("water" to MvtLayer("water", 4096, listOf(lake)))))
        val archive = PMTilesWriter.buildArchive(listOf(PMTilesWriter.TileSpec(tile.z, tile.x, tile.y, bytes)))
        val file = OfflineCountryFile(
            OfflineFileRole.BASEMAP,
            "countries/AT-20261226.pmtiles",
            archive.size.toLong(),
            OfflineCountryDigest.sha256Hex(archive),
            tile.z,
            tile.z
        )
        val extras = file.copy(role = OfflineFileRole.EXTRAS, path = "countries/AT-extras-20261226.pmtiles")
        val country = OfflineCountry(
            id = "AT",
            build = "20261226",
            schema = 4,
            bounds = OfflineBounds(10.0, 45.0, 16.0, 50.0),
            files = listOf(file, extras)
        )
        val files = OfflineCountryStore(File(context.cacheDir, "widget"))
        files.prepare()
        country.files.forEach { files.fileFor(it).writeBytes(archive) }
        assertThat(
            archives.reopen(listOf(InstalledCountryRecord(country, installedAtEpochMillis = 1L)), files)
        ).isEmpty()
    }
}
