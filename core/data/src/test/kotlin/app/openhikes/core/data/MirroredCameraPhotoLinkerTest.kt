package app.openhikes.core.data

import android.content.Context
import android.database.sqlite.SQLiteFullException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.photos.PhotoAssetIdentity
import app.openhikes.core.data.MediaStorePhotoLibraryMirrorTest.TestGallery
import app.openhikes.core.database.OpenHikesLocalDatabase
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MirroredCameraPhotoLinkerTest {
    private lateinit var localDb: OpenHikesLocalDatabase

    @Before
    fun setUp() {
        localDb = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            OpenHikesLocalDatabase::class.java
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        localDb.close()
    }

    @Test
    fun galleryProviderFailureKeepsTheCommittedCaptureASuccess() = runTest {
        withDelayedMirrorRaceHarness(StandardTestDispatcher(testScheduler), localDb) { harness ->
            val mirror = TestPhotoLibraryMirror().apply { nextThrown = SQLiteFullException("MediaStore is full") }
            val db = harness.openDb()
            val repo = harness.createRepo(db, mirror)
            val hikeId = harness.importFixtureHike(repo)

            val saved = try {
                repo.addCameraPhoto(hikeId, SeededPhotoGenerator.generateJpeg(21), saveToSystemLibrary = true)
            } finally {
                db.close()
            }

            val photo = saved.getOrThrow()
            assertThat(photo.assetLocalIdentifier).isNull()
            assertThat(harness.reopenPhotos(hikeId).keys).containsExactly(photo.id)
            assertThat(harness.hasOriginal(photo)).isTrue()
        }
    }

    @Test
    fun failedPublicationAndCleanupLeaveThePrivateCaptureUnlinked() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        withDelayedMirrorRaceHarness(dispatcher, localDb) { harness ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            val gallery =
                Robolectric.setupContentProvider(TestGallery::class.java, PhotoAssetIdentity.MEDIA_STORE_AUTHORITY)
            gallery.picture = harness.photosDir.resolve("gallery.jpg")
            gallery.publishedRows = 0
            gallery.onDelete = { throw SecurityException("Delete denied") }
            val mirror = MediaStorePhotoLibraryMirror(context, PhotoStagingManager(context, dispatcher), dispatcher)
            val db = harness.openDb()
            val repo = harness.createRepo(db, mirror)
            val hikeId = harness.importFixtureHike(repo)

            val jpeg = SeededPhotoGenerator.generateJpeg(25)
            val photo = try {
                repo.addCameraPhoto(hikeId, jpeg, saveToSystemLibrary = true).getOrThrow()
            } finally {
                db.close()
            }

            assertThat(gallery.deleteUri).isEqualTo(TestGallery.ROW)
            assertThat(photo.assetLocalIdentifier).isNull()
            val persisted = harness.reopenPhotos(hikeId).getValue(photo.id)
            assertThat(persisted.assetLocalIdentifier).isNull()
            val original = harness.photosDir.resolve(persisted.fileName)
            assertThat(PhotoBitmapDecoder.canOpen(original.readBytes())).isTrue()
        }
    }

    @Test
    fun cancellationReturnedByTheGalleryIsRethrownNotTreatedAsSuccess() = runTest {
        withDelayedMirrorRaceHarness(StandardTestDispatcher(testScheduler), localDb) { harness ->
            val mirror = TestPhotoLibraryMirror().apply {
                nextFailure = CancellationException("Gallery save cancelled")
            }
            val db = harness.openDb()
            val repo = harness.createRepo(db, mirror)
            val hikeId = harness.importFixtureHike(repo)

            val outcome = try {
                runCatching {
                    repo.addCameraPhoto(hikeId, SeededPhotoGenerator.generateJpeg(22), saveToSystemLibrary = true)
                }
            } finally {
                db.close()
            }

            assertThat(outcome.exceptionOrNull()).isInstanceOf(CancellationException::class.java)
        }
    }

    @Test
    fun cancellationWhileTheLinkCommitsStillReleasesTheRemovedDuplicateFiles() = runTest {
        withDelayedMirrorRaceHarness(StandardTestDispatcher(testScheduler), localDb) { harness ->
            val mirror = SuspendingPhotoLibraryMirror()
            val db = harness.openDb()
            var captureJob: Job? = null
            val repo = harness.createRepo(
                db,
                mirror,
                BeforeLinkHikePhotoDao(db.hikePhotoDao()) {
                    captureJob?.cancel()
                }
            )
            val hikeId = harness.importFixtureHike(repo)
            val jpeg = SeededPhotoGenerator.generateJpeg(23)
            val capture = async { repo.addCameraPhoto(hikeId, jpeg, saveToSystemLibrary = true) }
            captureJob = capture
            val (committedA, duplicateB) = try {
                mirror.entered.await()
                val a = db.hikePhotoDao().getByHikeId(hikeId.value).single().toDomain()
                val b = repo.addPickedPhoto(hikeId, jpeg, "asset-cancel", harness.spot, placeId = null).getOrThrow()
                mirror.release.complete(Result.success("asset-cancel"))
                capture.join()
                a to b
            } finally {
                db.close()
            }

            assertThat(capture.isCancelled).isTrue()
            val persisted = harness.reopenPhotos(hikeId)
            assertThat(persisted.keys).containsExactly(committedA.id)
            assertThat(persisted[committedA.id]?.assetLocalIdentifier).isEqualTo("asset-cancel")
            assertThat(harness.hasOriginal(committedA)).isTrue()
            assertThat(harness.hasOriginal(duplicateB)).isFalse()
        }
    }

    @Test
    fun pickerRefileRacingTheLinkReportsOnlyAFilingThatPersisted() = runTest {
        withDelayedMirrorRaceHarness(StandardTestDispatcher(testScheduler), localDb) { harness ->
            val mirror = SuspendingPhotoLibraryMirror()
            val db = harness.openDb()
            val lookup = PausingAssetLookupHikePhotoDao(db.hikePhotoDao(), db)
            val repo = harness.createRepo(db, mirror, lookup)
            val hikeId = harness.importFixtureHike(repo, placeIds = listOf("place-1", "place-2"))
            val jpeg = SeededPhotoGenerator.generateJpeg(24)
            try {
                val capture = async {
                    repo.addCameraPhoto(hikeId, jpeg, 1_780_000_100_000L, harness.spot, "place-1", true)
                }
                mirror.entered.await()
                repo.addPickedPhoto(hikeId, jpeg, "asset-refile", harness.spot, placeId = null).getOrThrow()
                lookup.armed = true
                val picker = async { repo.addPickedPhoto(hikeId, jpeg, "asset-refile", harness.spot, "place-2") }
                val pausedAfterLookup = select {
                    lookup.paused.onAwait { true }
                    picker.onAwait { false }
                }
                if (pausedAfterLookup) {
                    mirror.release.complete(Result.success("asset-refile"))
                    capture.await().getOrThrow()
                    lookup.resume.complete(Unit)
                }
                val refiled = picker.await().getOrThrow()

                assertThat(refiled.placeId).isEqualTo("place-2")
                assertThat(db.hikePhotoDao().getById(refiled.id)?.placeId).isEqualTo("place-2")
                mirror.release.complete(Result.success("asset-refile"))
                assertThat(capture.await().getOrThrow().assetLocalIdentifier).isEqualTo("asset-refile")
            } finally {
                db.close()
            }
            assertThat(harness.reopenPhotos(hikeId).values.map { it.assetLocalIdentifier })
                .containsExactly("asset-refile")
        }
    }
}
