package app.openhikes.core.data

import android.content.Context
import android.database.SQLException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.database.entity.HikePhotoEntity
import app.openhikes.core.model.CommonsCopy
import app.openhikes.core.model.CommonsPhotoRefetchOutcome
import app.openhikes.core.model.CommonsPhotoRefetchSource
import app.openhikes.core.model.CommonsPictureAnswer
import app.openhikes.core.model.CommonsRefetchHold
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikePhotoLicense
import app.openhikes.core.testing.FakeCommonsPhotoRefetchSource
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CommonsPhotoRefetchRepositoryTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val hikeId = HikeId("saved-trail")
    private val source = FakeCommonsPhotoRefetchSource()
    private val pictureBytes = SeededPhotoGenerator.generateJpeg(3)
    private lateinit var database: OpenHikesDatabase
    private lateinit var photosDir: File
    private lateinit var photoStore: HikePhotoStore

    private val license = HikePhotoLicense(
        name = "CC BY-SA 4.0",
        url = "https://creativecommons.org/licenses/by-sa/4.0/",
        sourceUrl = "https://commons.wikimedia.org/wiki/File:Falls.jpg",
        fileSha1 = "abc123"
    )
    private val copy = HikePhoto(
        id = "commons-copy",
        hikeId = hikeId,
        capturedAtEpochMillis = 1_000L,
        importedAuthorName = "Clara Berg",
        license = license
    )

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, OpenHikesDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
        if (::photosDir.isInitialized) photosDir.deleteRecursively()
    }

    @Test
    fun aMissingFileThatLaterArrivesIsSavedUnderTheSameRowWithItsCredit() = runTest {
        val repository = createRepository()
        insertHikeWithPhotos(copy)
        source.defaultAnswer = CommonsPictureAnswer.Unanswered(CommonsRefetchHold.OFFLINE)

        assertThat(repository.refetch(copy))
            .isEqualTo(CommonsPhotoRefetchOutcome.NotNow(CommonsRefetchHold.OFFLINE))
        assertThat(photoStore.hasOriginalFile(copy)).isFalse()

        source.defaultAnswer = CommonsPictureAnswer.Picture(pictureBytes)
        assertThat(repository.refetch(copy)).isEqualTo(CommonsPhotoRefetchOutcome.Restored)

        assertThat(photoStore.readOriginalBytes(copy)).isEqualTo(pictureBytes)
        assertThat(photoStore.readOrBuildThumbnailBytes(copy)).isNotNull()
        val rows = database.hikePhotoDao().getByHikeId(hikeId.value)
        assertThat(rows.map { it.id }).containsExactly(copy.id)
        assertThat(rows.single().importedAuthorName).isEqualTo("Clara Berg")
        assertThat(Json.decodeFromString<HikePhotoLicense>(rows.single().licenseJson!!)).isEqualTo(license)
        // Each tap asked afresh: the earlier offline answer was not remembered.
        assertThat(source.askedCopies).hasSize(2)
        assertThat(source.askedCopies.first().fileTitle).isEqualTo("Falls.jpg")
    }

    @Test
    fun aRefusedRevisionIsGoneFromCommonsAndKeepsNothing() = runTest {
        val repository = createRepository()
        insertHikeWithPhotos(copy)
        source.defaultAnswer = CommonsPictureAnswer.Refused

        assertThat(repository.refetch(copy)).isEqualTo(CommonsPhotoRefetchOutcome.GoneFromCommons)
        assertThat(photoStore.hasOriginalFile(copy)).isFalse()
        assertThat(database.hikePhotoDao().getById(copy.id)).isNotNull()
    }

    @Test
    fun bytesThatAreNoImageAreNeverWritten() = runTest {
        val repository = createRepository()
        insertHikeWithPhotos(copy)
        source.defaultAnswer = CommonsPictureAnswer.Picture("<html>busy</html>".toByteArray())

        assertThat(repository.refetch(copy))
            .isEqualTo(CommonsPhotoRefetchOutcome.NotNow(CommonsRefetchHold.UNANSWERED))
        assertThat(photosDir.listFiles().orEmpty().filter { it.isFile }).isEmpty()
    }

    @Test
    fun theHikersOwnPhotoAndAPlaceOnlyMarkerNeverReachCommons() = runTest {
        val repository = createRepository()
        val own = HikePhoto(id = "own", hikeId = hikeId, capturedAtEpochMillis = 2_000L)
        val placeOnly = HikePhoto(id = "marker", hikeId = hikeId, capturedAtEpochMillis = 3_000L, isPlaceOnly = true)
        insertHikeWithPhotos(own, placeOnly)

        assertThat(repository.refetch(own)).isEqualTo(CommonsPhotoRefetchOutcome.NotACommonsCopy)
        assertThat(repository.refetch(placeOnly)).isEqualTo(CommonsPhotoRefetchOutcome.NotACommonsCopy)
        assertThat(source.askedCopies).isEmpty()
    }

    @Test
    fun repeatedTapsShareOneRequest() = runTest {
        val repository = createRepository()
        insertHikeWithPhotos(copy)
        source.defaultAnswer = CommonsPictureAnswer.Picture(pictureBytes)
        source.hold()

        val first = async { repository.refetch(copy) }
        val second = async { repository.refetch(copy) }
        source.askCount.first { it == 1 }
        source.release()

        assertThat(first.await()).isEqualTo(CommonsPhotoRefetchOutcome.Restored)
        assertThat(second.await()).isEqualTo(CommonsPhotoRefetchOutcome.Restored)
        assertThat(source.askedCopies).hasSize(1)
    }

    @Test
    fun aPictureArrivingForAPhotoDeletedMeanwhileIsNotKept() = runTest {
        val repository = createRepository()
        insertHikeWithPhotos(copy)
        source.defaultAnswer = CommonsPictureAnswer.Picture(pictureBytes)
        source.hold()

        val pending = async { repository.refetch(copy) }
        source.askCount.first { it == 1 }
        database.hikePhotoDao().deleteById(hikeId.value, copy.id)
        source.release()

        assertThat(pending.await()).isEqualTo(CommonsPhotoRefetchOutcome.PhotoRemoved)
        assertThat(photoStore.hasOriginalFile(copy)).isFalse()
    }

    @Test
    fun leavingTheViewerStopsOnlyTheWaitAndThePictureIsKept() = runTest {
        val repository = createRepository()
        insertHikeWithPhotos(copy)
        source.defaultAnswer = CommonsPictureAnswer.Picture(pictureBytes)
        source.hold()

        val viewer = launch { repository.refetch(copy) }
        source.askCount.first { it == 1 }
        viewer.cancel()
        source.release()

        // A request cancelled with the viewer would be asked again; the one still out is joined.
        assertThat(repository.refetch(copy)).isEqualTo(CommonsPhotoRefetchOutcome.Restored)
        assertThat(source.askedCopies).hasSize(1)
        assertThat(photoStore.hasOriginalFile(copy)).isTrue()
    }

    @Test
    fun aRequestThatFailedFreesThePhotoForTheNextTap() = runTest {
        var calls = 0
        val failingOnce = object : CommonsPhotoRefetchSource {
            override suspend fun picture(copy: CommonsCopy): CommonsPictureAnswer {
                calls += 1
                if (calls == 1) throw SQLException("disk I/O error")
                return CommonsPictureAnswer.Picture(pictureBytes)
            }
        }
        val repository = createRepository(failingOnce)
        insertHikeWithPhotos(copy)

        assertThat(repository.refetch(copy))
            .isEqualTo(CommonsPhotoRefetchOutcome.NotNow(CommonsRefetchHold.UNANSWERED))
        assertThat(repository.refetch(copy)).isEqualTo(CommonsPhotoRefetchOutcome.Restored)
        assertThat(calls).isEqualTo(2)
    }

    @Test
    fun twoPhotosDownloadSideBySideEachUnderItsOwnRow() = runTest {
        val other = copy.copy(
            id = "other-copy",
            license = license.copy(sourceUrl = "https://commons.wikimedia.org/wiki/File:Lake.jpg")
        )
        val repository = createRepository()
        insertHikeWithPhotos(copy, other)
        source.defaultAnswer = CommonsPictureAnswer.Picture(pictureBytes)
        source.hold()

        val first = async { repository.refetch(copy) }
        val second = async { repository.refetch(other) }
        source.askCount.first { it == 2 }
        source.release()

        assertThat(first.await()).isEqualTo(CommonsPhotoRefetchOutcome.Restored)
        assertThat(second.await()).isEqualTo(CommonsPhotoRefetchOutcome.Restored)
        assertThat(source.askedCopies.map { it.fileTitle }).containsExactly("Falls.jpg", "Lake.jpg")
        assertThat(photoStore.hasOriginalFile(copy)).isTrue()
        assertThat(photoStore.hasOriginalFile(other)).isTrue()
    }

    private fun TestScope.createRepository(
        source: CommonsPhotoRefetchSource = this@CommonsPhotoRefetchRepositoryTest.source
    ): CommonsPhotoRefetchRepository {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val (dir, store) = createTestPhotoStore(dispatcher, context)
        photosDir = dir
        photoStore = store
        return DefaultCommonsPhotoRefetchRepository(
            source = source,
            hikePhotoDao = database.hikePhotoDao(),
            photoStore = store,
            applicationScope = backgroundScope,
            ioDispatcher = dispatcher
        )
    }

    private suspend fun insertHikeWithPhotos(vararg photos: HikePhoto) {
        database.hikeDao().insertHike(
            HikeEntity(
                id = hikeId.value,
                title = "Saved Trail",
                customName = null,
                distanceMeters = 1_800.0,
                durationSeconds = null,
                dateEpochMillis = 0L,
                tintHex = "#2E7D32",
                routeWidthDp = 3.0,
                routeLinePatternId = "solid",
                routeBorderHex = "",
                isRecording = false,
                autoFollowEnabled = true,
                trackDescription = null,
                author = null,
                keywords = null,
                routePointCount = 0
            )
        )
        for (photo in photos) {
            database.hikePhotoDao().insert(
                HikePhotoEntity(
                    id = photo.id,
                    hikeId = photo.hikeId.value,
                    capturedAtEpochMillis = photo.capturedAtEpochMillis,
                    pathExtension = photo.pathExtension,
                    importedAuthorName = photo.importedAuthorName,
                    isPlaceOnly = photo.isPlaceOnly,
                    licenseJson = photo.license?.let { Json.encodeToString(it) }
                )
            )
        }
    }
}
