package app.openhikes.storage

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.data.HikePhotoStore
import app.openhikes.core.data.MapCacheRepository
import app.openhikes.core.data.StagedPlacePhotoStore
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.network.BrowsedVectorTilesDir
import app.openhikes.core.network.CommonsPhotoMetaDir
import app.openhikes.core.network.ElevationSquaresDir
import app.openhikes.core.network.HikingRouteSquaresDir
import app.openhikes.core.network.OverpassCuratedTrailsDir
import app.openhikes.core.network.OverpassPlacesDir
import app.openhikes.core.network.PlaceSquaresDir
import app.openhikes.core.network.RoutingSquaresDir
import app.openhikes.core.network.TrailCellsDir
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The production graph's *Map Cache*, measured and cleared against a seeded file tree laid out
 * where the app keeps everything: every cache it may free, and beside them every file it owns.
 *
 * MapLibre's ambient cache is not in this graph (the map module is a fake here); its own test
 * covers what it measures and how it clears.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class)
class MapCacheGraphTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Inject
    lateinit var mapCacheRepository: MapCacheRepository

    @Inject
    lateinit var offlineCountryStore: OfflineCountryStore

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    @Inject
    @ElevationSquaresDir
    lateinit var elevationSquaresDir: File

    @Inject
    @RoutingSquaresDir
    lateinit var routingSquaresDir: File

    @Inject
    @PlaceSquaresDir
    lateinit var placeSquaresDir: File

    @Inject
    @TrailCellsDir
    lateinit var trailCellsDir: File

    @Inject
    @OverpassCuratedTrailsDir
    lateinit var curatedTrailsDir: File

    @Inject
    @OverpassPlacesDir
    lateinit var overpassPlacesDir: File

    @Inject
    @CommonsPhotoMetaDir
    lateinit var commonsPhotoMetaDir: File

    @Inject
    @HikingRouteSquaresDir
    lateinit var hikingRouteSquaresDir: File

    @Inject
    @BrowsedVectorTilesDir
    lateinit var browsedVectorTilesDir: File

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() {
        journalDir.deleteRecursively()
    }

    @Test
    fun measuresEveryCacheAndClearingLeavesEveryOwnedFileInPlace() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val portableDatabase = context.getDatabasePath("openhikes_portable.db")
        val cached = listOf(
            seed(elevationSquaresDir, "N46E010.ohel", bytes = 120_000),
            seed(routingSquaresDir, "N46E010.ohgs", bytes = 80_000),
            seed(placeSquaresDir, "N46E010.ohps", bytes = 9_000),
            seed(trailCellsDir, "c_12_2190_1430.ohtc", bytes = 6_000),
            seed(curatedTrailsDir, "rel_123.json", bytes = 700),
            seed(overpassPlacesDir, "node_456.json", bytes = 300),
            seed(commonsPhotoMetaDir, "page_789.json", bytes = 200),
            seed(hikingRouteSquaresDir, "N46E010.ohrs", bytes = 4_000),
            seed(browsedVectorTilesDir, "basemap-14-8587-5548.ohvt", bytes = 110_000)
        )
        val owned = listOf(
            seed(offlineCountryStore.directory, "AT-20261117.pmtiles", bytes = 50_000),
            seed(offlineCountryStore.directory, "index.json", bytes = 400),
            seed(offlineCountryStore.stagingDirectory, "SI-20261117.pmtiles.partial", bytes = 3_000),
            seed(File(context.noBackupFilesDir, HikePhotoStore.DIRECTORY_NAME), "photo.jpg", bytes = 2_048),
            seed(
                File(context.noBackupFilesDir, StagedPlacePhotoStore.DIRECTORY_NAME),
                "staged-draft.img",
                bytes = 2_048
            ),
            seed(journalDir, "recording.otrk", bytes = 1_024),
            seed(context.noBackupFilesDir, "openhikes_local.db", bytes = 4_096),
            seed(File(context.noBackupFilesDir, "datastore"), "map_viewpoint.pb", bytes = 32),
            seed(File(context.noBackupFilesDir, "widget"), "snapshot.json", bytes = 256),
            seed(requireNotNull(portableDatabase.parentFile), portableDatabase.name, bytes = 8_192),
            seed(File(context.filesDir, "datastore"), "user_preferences.pb", bytes = 64),
            seed(File(context.cacheDir, "camera_captures"), "capture.jpg", bytes = 3_000),
            seed(File(context.cacheDir, "community_staging"), "thumbnail.jpg", bytes = 1_500)
        )

        assertThat(mapCacheRepository.measure().bytes).isEqualTo(cached.sumOf { it.second.toLong() })

        assertThat(mapCacheRepository.clear().bytes).isEqualTo(0L)

        cached.forEach { (file, _) -> assertThat(file.exists()).isFalse() }
        owned.forEach { (file, bytes) -> assertThat(file.length()).isEqualTo(bytes.toLong()) }
    }

    private fun seed(directory: File, name: String, bytes: Int): Pair<File, Int> {
        directory.mkdirs()
        val file = File(directory, name)
        file.writeBytes(ByteArray(bytes))
        return file to bytes
    }
}
