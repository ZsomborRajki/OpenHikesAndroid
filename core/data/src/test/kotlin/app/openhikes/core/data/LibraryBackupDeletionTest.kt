package app.openhikes.core.data

import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LibraryBackupDeletionTest {
    private lateinit var phone: BackupTestPhone
    private lateinit var gate: GatedPhotoStore
    private val jpeg = SeededPhotoGenerator.generateJpeg(7)

    @After
    fun tearDown() {
        phone.close()
    }

    @Test
    fun restoreReusesTheIdOnlyAfterDelayedDeletionHasRemovedTheOldFile() = runTest {
        val hikeId = backUpHike()
        val original = phone.db.hikePhotoDao().getAll().single().toDomain()
        val line = requireNotNull(phone.repository.observeHike(hikeId).first()).route
        val revision = TrailWalkRecord.routeRevision(line)
        gate.pauseCleanup = true
        val deletion = async { phone.repository.deleteHike(hikeId).getOrThrow() }
        gate.paused.await()
        val restore = try {
            assertThat(phone.db.hikeDao().getHikeById(hikeId.value)).isNull()
            assertThat(phone.photoStore.hasOriginalFile(original)).isTrue()
            assertThat(phone.repository.isRouteSuperseded(hikeId, revision)).isTrue()
            async { phone.backup.restore(URI) }.also { gate.contender.await() }
        } finally {
            gate.resume.complete(Unit)
        }
        deletion.await()
        assertThat(assertRestored(restore.await(), hikeId).id).isEqualTo(original.id)
        assertThat(phone.repository.isRouteSuperseded(hikeId, revision)).isFalse()
        assertThat(phone.repository.isRouteSuperseded(hikeId, TrailWalkRecord.routeRevision(line.reversed()))).isTrue()
    }

    @Test
    fun restoreAlreadyHoldingTheLockSeesTheOtherHikesPhotoIdBeforeDeletionFreesIt() = runTest {
        val hikeId = backUpHike()
        // Another hike now owns the archived photo ID on this phone.
        val original = phone.db.hikePhotoDao().getAll().single().toDomain()
        phone.repository.deleteHike(hikeId).getOrThrow()
        val other = importHike()
        phone.repository.addPickedPhoto(other, SeededPhotoGenerator.generateJpeg(8), photoId = original.id)
            .getOrThrow()
        gate.pauseRestore = true
        val restore = async { phone.backup.restore(URI) }
        gate.paused.await()
        val deletion = try {
            async { phone.repository.deleteHike(other).getOrThrow() }.also { gate.contender.await() }
        } finally {
            gate.resume.complete(Unit)
        }
        deletion.await()
        assertThat(assertRestored(restore.await(), hikeId).id).isNotEqualTo(original.id)
        assertThat(phone.photoStore.hasOriginalFile(original)).isFalse()
    }

    private suspend fun TestScope.backUpHike(): HikeId {
        phone = BackupTestPhone(
            ApplicationProvider.getApplicationContext(),
            StandardTestDispatcher(testScheduler),
            InMemoryLibraryArchiveFileIo(),
            backgroundScope,
            LibraryStorage.Durable
        ) { GatedPhotoStore(it).also { store -> gate = store } }
        val id = importHike()
        phone.repository.addPickedPhoto(id, jpeg).getOrThrow()
        assertThat(phone.backup.backUp(URI)).isEqualTo(LibraryBackupOutcome.BackedUp(hikeCount = 1, photoCount = 1))
        return id
    }

    private suspend fun importHike(): HikeId {
        val result = phone.repository.importGpxBytes(TestFixtures.thumseeLoopFastGpxBytes(), "Trail.gpx")
        return (result as GpxImportResult.Success).importedHikes.single().id
    }

    private suspend fun assertRestored(outcome: LibraryBackupOutcome, id: HikeId): HikePhoto {
        assertThat(outcome).isEqualTo(
            LibraryBackupOutcome.Restored(restoredHikeCount = 1, alreadyPresentCount = 0, unreadableCount = 0)
        )
        val photo = phone.db.hikePhotoDao().getByHikeId(id.value).single().toDomain()
        assertThat(phone.photoStore.readOriginalBytes(photo)).isEqualTo(jpeg)
        return photo
    }

    private class GatedPhotoStore(private val disk: HikePhotoStore) : HikePhotoStore by disk {
        var pauseCleanup = false
        var pauseRestore = false
        val paused = CompletableDeferred<Unit>()
        val contender = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()

        override suspend fun <T> withArchiveWrites(block: suspend () -> T): T {
            if (paused.isCompleted) contender.complete(Unit)
            return disk.withArchiveWrites {
                check(!paused.isCompleted || resume.isCompleted) { "Entered while file cleanup was paused" }
                if (pauseRestore) pause()
                block()
            }
        }

        override suspend fun deleteFiles(photos: List<HikePhoto>) {
            if (pauseCleanup) pause()
            check(!paused.isCompleted || resume.isCompleted) { "Deleted files while restore was paused" }
            disk.deleteFiles(photos)
        }

        private suspend fun pause() {
            paused.complete(Unit)
            resume.await()
        }
    }

    private companion object {
        const val URI = "content://picked/backup.zip"
    }
}
