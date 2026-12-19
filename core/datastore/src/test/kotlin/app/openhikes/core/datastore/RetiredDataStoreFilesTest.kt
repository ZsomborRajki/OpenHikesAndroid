package app.openhikes.core.datastore

import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RetiredDataStoreFilesTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun theRememberedProAnswerIsDeletedAndEveryOtherStoreStays() = runTest {
        val noBackup = tempFolder.newFolder("no_backup")
        val stores = File(noBackup, "datastore").apply { mkdirs() }
        val entitlement = File(stores, "pro_entitlement.pb").apply { writeBytes(byteArrayOf(8, 1)) }
        val kept = listOf("first_run_tips.pb", "map_viewpoint.pb", "armed_trail.pb").map { name ->
            File(stores, name).apply { writeBytes(byteArrayOf(1)) }
        }

        retiredFiles(noBackup).start()
        testScheduler.runCurrent()

        assertThat(entitlement.exists()).isFalse()
        kept.forEach { assertThat(it.exists()).isTrue() }
    }

    @Test
    fun theScratchCopyOfAWriteCutShortIsDeletedToo() = runTest {
        val noBackup = tempFolder.newFolder("no_backup")
        val stores = File(noBackup, "datastore").apply { mkdirs() }
        // DataStore writes `<file>.tmp` and renames it over the file; a process killed between the
        // two leaves the scratch copy behind, with or without the file itself.
        val scratch = File(stores, "pro_entitlement.pb.tmp").apply { writeBytes(byteArrayOf(8, 1)) }
        val otherScratch = File(stores, "map_viewpoint.pb.tmp").apply { writeBytes(byteArrayOf(1)) }

        retiredFiles(noBackup).start()
        testScheduler.runCurrent()

        assertThat(scratch.exists()).isFalse()
        assertThat(otherScratch.exists()).isTrue()
    }

    @Test
    fun aDeviceThatNeverHadTheFileIsLeftAsItIs() = runTest {
        val noBackup = tempFolder.newFolder("no_backup")

        retiredFiles(noBackup).start()
        testScheduler.runCurrent()

        assertThat(noBackup.listFiles().orEmpty()).isEmpty()
    }

    private fun TestScope.retiredFiles(noBackup: File): RetiredDataStoreFiles =
        RetiredDataStoreFiles(noBackup, StandardTestDispatcher(testScheduler), backgroundScope)
}
