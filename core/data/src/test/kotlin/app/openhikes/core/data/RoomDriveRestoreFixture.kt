package app.openhikes.core.data

import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.backup.LibraryArchiveCodec
import app.openhikes.core.common.backup.LibraryArchiveLimits
import app.openhikes.core.common.backup.StagedArchiveHike
import app.openhikes.core.common.sync.DriveFile
import app.openhikes.core.common.sync.DriveHike
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.testing.EnglishHikeTitleWords
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope

internal open class RoomDriveRestoreFixture : RoomDriveFixture() {
    protected suspend fun waitForDeletion(witness: Phone) {
        val deletion = files.records.toMap()
        val uploads = files.uploads
        val local = checkNotNull(witness.read())
        files.records.clear()
        repeat(2) { witness.expectRetry() }
        assertThat(files.records).isEmpty()
        assertThat(witness.read()).isEqualTo(local)
        files.records.putAll(deletion)
        repeat(2) { witness.sync() }
        assertThat(remote().hike).isEqualTo(local)
        assertThat(files.uploads).isEqualTo(uploads + 1)
    }

    protected suspend fun verifyNewerDeletionSurvives(witness: Phone) {
        val newer = DriveHike.changed("hill", trail, remote().version, "other")
        val deletion = DriveHike.changed("hill", null, newer.version, "other")
        files.records[DriveFile("newer", "hill")] = codec.encode(deletion)
        val untouched = files.records.toMap()
        repeat(2) { witness.expectRetry() }
        assertThat(files.records).isEqualTo(untouched)
        assertThat(witness.read()).isNotNull()
        assertThat(files.uploads).isEqualTo(2)
    }

    protected suspend fun verifyRecoveryDefers(restored: Phone) {
        val local = checkNotNull(restored.read())
        val deletion = files.records.toMap()
        files.records.clear()

        repeat(2) { restored.expectRetry() }
        assertThat(files.records).isEmpty()
        files.records.putAll(deletion)
        repeat(2) { restored.expectRetry() }
        assertThat(files.records).isEqualTo(deletion)
        assertThat(restored.read()).isEqualTo(local)
        assertThat(files.uploads).isEqualTo(2)
    }

    protected suspend fun TestScope.restoreAndSync(upgraded: Phone) {
        assertThat(importBackup(upgraded).restoredHikeCount).isEqualTo(1)
        upgraded.hikes.updateCustomName("hill", "Restored")
        repeat(2) { upgraded.sync() }
        assertThat(remote().hike?.customName).isEqualTo("Restored")
        assertThat(remote().hike).isEqualTo(upgraded.read())
        assertThat(files.uploads).isEqualTo(3)
    }

    protected suspend fun TestScope.importBackup(
        upgraded: Phone,
        recovering: Boolean = false,
        archive: ArchivedHike = trail
    ): LibraryBackupOutcome.Restored {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val (dir, store) = createTestPhotoStore(dispatcher)
        try {
            val record = File(dir, "hill.json")
            record.outputStream().use { LibraryArchiveCodec.encodeHike(archive, it) }
            val importer = LibraryArchiveImporter(
                database = upgraded.db.portable,
                recovering = recovering,
                hikeDao = upgraded.hikes,
                trailPointDao = upgraded.places,
                hikeWalkDao = upgraded.walks,
                hikePhotoDao = upgraded.photos,
                localStateRepairer = HikeLocalStateRepairer(upgraded.hikes, upgraded.local, dispatcher, dispatcher),
                photoStore = store,
                defaultDispatcher = dispatcher
            )
            return importer.restore(
                listOf(StagedArchiveHike(record, emptyMap())),
                LibraryArchiveLimits(),
                EnglishHikeTitleWords
            ) { _, _ -> }
        } finally {
            dir.deleteRecursively()
        }
    }
}
