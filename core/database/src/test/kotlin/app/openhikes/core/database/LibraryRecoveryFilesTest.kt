package app.openhikes.core.database

import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryRecoveryFilesTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun successfulInstallationKeepsAllOriginalsIncludingSidecarsUntilAskedToRemoveThem() {
        val fixture = Fixture(temp.newFolder())
        val recovery = fixture.newRecovery()
        fixture.prepare(recovery)

        recovery.install()
        fixture.newRecovery().rollBackInterrupted()

        fixture.assertReplacements()
        val retained = fixture.root.listFiles()!!.single()
        assertThat(retained.resolve("originals/portable/library.db").readText()).isEqualTo("original portable")
        assertThat(retained.resolve("originals/portable/library.db-wal").readText()).isEqualTo("original wal")
        assertThat(retained.resolve("originals/portable/library.db-shm").readText()).isEqualTo("original shm")
        assertThat(retained.resolve("originals/local/device.db-journal").readText()).isEqualTo("original journal")
        assertThat(retained.resolve("originals/hike_photos/photo.jpeg").readText()).isEqualTo("original photo")
        assertThat(recovery.hasRetainedLibrary()).isTrue()

        assertThat(recovery.deleteRetainedLibraries()).isTrue()

        assertThat(recovery.hasRetainedLibrary()).isFalse()
        fixture.assertReplacements()
    }

    @Test
    fun interruptionAfterEachMoveBeforeCommitRestoresAllNamesAndOriginalBytes() {
        for (move in 1 until COMMIT_MOVE) {
            val fixture = Fixture(temp.newFolder())
            val before = fixture.snapshot()
            val recovery = fixture.crashingAfter(move)
            fixture.prepare(recovery)

            assertThrows(ProcessStopped::class.java, recovery::install)
            fixture.newRecovery().rollBackInterrupted()

            assertThat(fixture.snapshot()).isEqualTo(before)
            assertThat(fixture.newRecovery().hasRetainedLibrary()).isFalse()
        }
    }

    @Test
    fun interruptionAfterCommitKeepsTheReplacementAndTheQuarantinedOriginals() {
        val fixture = Fixture(temp.newFolder())
        val recovery = fixture.crashingAfter(COMMIT_MOVE)
        fixture.prepare(recovery)

        assertThrows(ProcessStopped::class.java, recovery::install)
        fixture.newRecovery().rollBackInterrupted()

        fixture.assertReplacements()
        assertThat(fixture.newRecovery().hasRetainedLibrary()).isTrue()
    }

    @Test
    fun rollbackCanItselfBeInterruptedAfterEachMoveAndResumed() {
        for (move in 1 until COMMIT_MOVE) {
            val fixture = Fixture(temp.newFolder())
            val before = fixture.snapshot()
            val recovery = fixture.crashingAfter(COMMIT_MOVE - 1)
            fixture.prepare(recovery)

            assertThrows(ProcessStopped::class.java, recovery::install)
            assertThrows(ProcessStopped::class.java, fixture.crashingAfter(move)::rollBackInterrupted)
            fixture.newRecovery().rollBackInterrupted()

            assertThat(fixture.snapshot()).isEqualTo(before)
        }
    }

    @Test
    fun failureInstallingReplacementWithAMissingOriginalDoesNotCreateAnEmptyLibrary() {
        val fixture = Fixture(temp.newFolder())
        assertThat(fixture.local.delete()).isTrue()
        val before = fixture.snapshot()
        val recovery = fixture.newRecovery { from, to ->
            if (from.name == "photos") throw IOException("Synthetic rename failure")
            atomicRename(from, to)
        }
        fixture.prepare(recovery)

        assertThrows(IOException::class.java, recovery::install)
        recovery.rollBackInterrupted()

        assertThat(fixture.snapshot()).isEqualTo(before)
        assertThat(fixture.local.exists()).isFalse()
    }

    private class Fixture(private val appDir: File) {
        private val databases = appDir.resolve("databases").apply { mkdir() }
        private val noBackup = appDir.resolve("no_backup").apply { mkdir() }
        val root = noBackup.resolve(LibraryRecoveryFiles.DIRECTORY_NAME)
        private val portable = databases.resolve("library.db").apply { writeText("original portable") }
        val local = noBackup.resolve("device.db").apply { writeText("original local") }
        private val photos = noBackup.resolve("hike_photos").apply { mkdir() }
        private val journal = noBackup.resolve("recording.json").apply { writeText("kept recording") }

        init {
            databases.resolve("library.db-wal").writeText("original wal")
            databases.resolve("library.db-shm").writeText("original shm")
            noBackup.resolve("device.db-journal").writeText("original journal")
            photos.resolve("photo.jpeg").writeText("original photo")
        }

        fun snapshot(): Map<String, String> = appDir.walkTopDown()
            .onEnter { it != root }
            .filter { it.isFile }
            .associate { it.relativeTo(appDir).path to it.readText() }

        fun prepare(recovery: LibraryRecoveryFiles) {
            recovery.prepare(keepPortable = false, keepLocal = false)
            recovery.portable.writeText("restored portable")
            recovery.local.writeText("restored local")
            recovery.photos.resolve("photo.jpeg").writeText("restored photo")
        }

        fun newRecovery(rename: (File, File) -> Unit = ::atomicRename) =
            LibraryRecoveryFiles(root, portable, local, photos, rename)

        fun crashingAfter(move: Int): LibraryRecoveryFiles {
            var remaining = move
            return newRecovery { from, to ->
                atomicRename(from, to)
                remaining -= 1
                if (remaining == 0) throw ProcessStopped()
            }
        }

        fun assertReplacements() {
            assertThat(portable.readText()).isEqualTo("restored portable")
            assertThat(local.readText()).isEqualTo("restored local")
            assertThat(photos.resolve("photo.jpeg").readText()).isEqualTo("restored photo")
            assertThat(journal.readText()).isEqualTo("kept recording")
            assertThat(databases.resolve("library.db-wal").exists()).isFalse()
            assertThat(databases.resolve("library.db-shm").exists()).isFalse()
            assertThat(noBackup.resolve("device.db-journal").exists()).isFalse()
        }
    }

    private class ProcessStopped : Error()

    private companion object {
        const val COMMIT_MOVE = 10

        fun atomicRename(from: File, to: File) {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
        }
    }
}
