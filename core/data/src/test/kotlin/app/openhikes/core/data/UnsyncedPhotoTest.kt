package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikePhotoSearchPlan
import app.openhikes.core.model.LibraryPhotoMatch
import app.openhikes.core.model.PhotoLibraryAsset
import app.openhikes.core.model.PhotoMatchEvidence
import com.google.common.truth.Truth.assertThat
import java.io.SyncFailedException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A photo whose original the phone took but could not store, as when it is full: it never gets a row. */
@RunWith(RobolectricTestRunner::class)
class UnsyncedPhotoTest {
    @get:Rule
    val photos = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val portableDb = Room.inMemoryDatabaseBuilder(context, OpenHikesDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private val localDb = Room.inMemoryDatabaseBuilder(context, OpenHikesLocalDatabase::class.java)
        .allowMainThreadQueries()
        .build()

    @After
    fun tearDown() {
        portableDb.close()
        localDb.close()
    }

    @Test
    fun takenPickedAndFoundPhotosFailAndLeaveNothingOnTheHikeOrTheDisk() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val refusal = SyncFailedException("No space left on device")
        val store = DiskHikePhotoStore(photos.root, dispatcher, dispatcher, syncFile = { throw refusal })
        val repo = createTestHikeRepository(context, portableDb, localDb, store, dispatcher)
        val hikeId = importFixtureHike(repo)
        val route = repo.observeHike(hikeId).first()!!.route
        val jpeg = SeededPhotoGenerator.generateJpeg(1)

        val results = listOf(
            repo.addCameraPhoto(hikeId, jpeg, MATCH.asset.createdAtEpochMillis, SPOT),
            repo.addPickedPhoto(hikeId, jpeg, assetLocalIdentifier = null, fallbackCoordinate = SPOT),
            repo.addDiscoveredPhoto(hikeId, jpeg, MATCH, HikePhotoSearchPlan.fingerprint(route, emptyList()))
        )

        for (result in results) assertThat(result.exceptionOrNull()).isSameInstanceAs(refusal)
        assertThat(repo.observeHike(hikeId).first()!!.photos).isEmpty()
        assertThat(photos.root.walk().filter { it.isFile }.toList()).isEmpty()
    }

    private companion object {
        val SPOT = GeoCoordinate(47.7185, 12.8318)
        val MATCH = LibraryPhotoMatch(
            asset = PhotoLibraryAsset("lib-1", 1_780_000_100_000L, SPOT),
            coordinate = SPOT,
            evidence = PhotoMatchEvidence.TIME_AND_PLACE,
            secondsFromFix = 0.0
        )
    }
}
