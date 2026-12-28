package app.openhikes.core.data

import android.content.Context
import android.net.Uri
import android.system.ErrnoException
import android.system.OsConstants
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.backup.LibraryArchiveLimits
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.model.LibraryBackupFailure
import app.openhikes.core.model.LibraryBackupOperation
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.model.LibraryBackupState
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.FileDescriptor
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.Executor
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A backup or restore whose file provider throws, from the start to the outcome the hiker is shown. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LibraryBackupProviderFailureTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val provider = TestDocumentsProvider.install()
    private val phones = mutableListOf<BackupTestPhone>()
    private lateinit var document: File

    @Before
    fun setUp() {
        document = temp.newFile()
        provider.document = document
    }

    @After
    fun tearDown() {
        phones.forEach(BackupTestPhone::close)
    }

    @Test
    fun aBackupWhoseFileCannotBeOpenedIsAFailedWriteAndCostsNoOlderFile() = runTest {
        val phone = launchApp()
        phone.importHike()
        for (failure in TestDocumentsProvider.failures()) {
            for (older in listOf("", "An older backup")) {
                for (failing in listOf(setOf("wt", "w"), setOf("query", "wt", "w", "r", "delete"))) {
                    document.writeText(older)
                    provider.listed = "My Hikes.zip" to older.length.toLong()
                    provider.onCall = { call -> if (call in failing) throw failure }

                    assertThat(phone.backUp()).isEqualTo(WRITE_FAILED)

                    // Even an apparently empty file could be an older backup behind a stale read.
                    assertThat(document.exists()).isTrue()
                    assertThat(document.readText()).isEqualTo(older)
                    assertSaysNothingAtLaunch()
                }
            }
        }

        provider.onCall = {}
        assertThat(phone.backUp()).isEqualTo(BACKED_UP_ONE)
        assertThat(phone.restore()).isEqualTo(NOTHING_NEW)
    }

    @Test
    fun aProviderThatCannotTruncateCannotReplaceAnOlderBackupWithAShorterOrEmptyOne() = runTest {
        writeTwoHikes()
        val older = document.readBytes()
        provider.keepsTailOnPlainWrite = true
        provider.onCall = { mode -> if (mode == "wt") throw UnsupportedOperationException() }
        val phone = launchApp()
        for (count in 0..1) {
            if (count == 1) phone.importHike()
            for (size in listOf(document.length(), null, -1L, 0L)) {
                provider.listed = "My Hikes.zip" to size
                provider.calls.clear()

                assertThat(phone.backUp()).isEqualTo(WRITE_FAILED)

                assertThat(provider.calls).containsNoneOf("w", "delete")
                assertThat(document.readBytes()).isEqualTo(older)
                assertThat(hikeEntries()).containsExactly("hikes/1/hike.json", "hikes/2/hike.json")
            }
        }
        provider.document = temp.newFile()
        provider.listed = "New backup.zip" to 0L
        assertThat(phone.backUp()).isEqualTo(BACKED_UP_ONE)
        assertThat(hikeEntries()).containsExactly("hikes/1/hike.json")
    }

    @Test
    fun anEmptyReadCacheCannotAuthorizeDeletionWhenPlainWriteFailsToOpen() = runTest {
        writeTwoHikes()
        val older = document.readBytes()
        val cachedView = temp.newFile()
        provider.listed = "My Hikes.zip" to 0L
        provider.calls.clear()
        provider.onCall = { mode ->
            provider.document = if (mode == "r") cachedView else document
            if (mode == "wt" || mode == "w") throw UnsupportedOperationException()
        }

        assertThat(launchApp().backUp()).isEqualTo(WRITE_FAILED)

        assertThat(provider.calls).containsExactly("query", "wt", "r", "w").inOrder()
        assertThat(document.readBytes()).isEqualTo(older)
        assertThat(hikeEntries()).containsExactly("hikes/1/hike.json", "hikes/2/hike.json")
    }

    @Test
    fun aCachedPartialWriteCannotAuthorizeDeletingAnIncomingBackup() = runTest {
        writeTwoHikes()
        val incoming = document.readBytes()
        provider.listed = "My Hikes.zip" to 0L
        provider.keepsTailOnPlainWrite = true
        for (onSync in listOf(false, true)) {
            val cached = temp.newFile()
            provider.calls.clear()
            // Reads match exactly what our write produced. Deletion acts on the current document.
            provider.onCall = { mode ->
                provider.document = if (mode == "delete") document else cached
                if (mode == "wt") throw UnsupportedOperationException()
            }
            val phone = if (onSync) {
                launchApp(fsync = { throw ErrnoException("fsync", OsConstants.ENOSPC) })
            } else {
                launchApp(duringWrite = { throw IOException("Write failed") })
            }

            assertThat(phone.backUp()).isEqualTo(WRITE_FAILED)
            assertThat(cached.length()).isGreaterThan(0L)
            assertThat(provider.calls).doesNotContain("delete")
            assertThat(document.readBytes()).isEqualTo(incoming)
        }
    }

    @Test
    fun aRefusedPreflightCannotDeleteABackupHiddenByAnEmptyReadCache() = runTest {
        writeTwoHikes()
        val incoming = document.readBytes()
        val cached = temp.newFile()
        val phone = launchApp()
        phone.importHike()
        phone.backup.archiveLimits = LibraryArchiveLimits(maxHikeRecordBytes = 1)
        provider.listed = "My Hikes.zip" to 0L
        provider.calls.clear()
        provider.onCall = { mode -> provider.document = if (mode == "r") cached else document }

        assertThat(phone.backUp()).isEqualTo(TOO_LARGE)

        assertThat(provider.calls).containsExactly("query")
        assertThat(document.readBytes()).isEqualTo(incoming)
    }

    @Test
    fun aBackupThatArrivesAsPlainWriteOpensIsPreserved() = runTest {
        writeTwoHikes()
        val older = document.readBytes()
        document.writeBytes(byteArrayOf())
        provider.listed = "My Hikes.zip" to 0L
        provider.keepsTailOnPlainWrite = true
        provider.calls.clear()
        provider.onCall = { mode ->
            if (mode == "wt") throw UnsupportedOperationException()
            if (mode == "w") document.writeBytes(older)
        }

        assertThat(launchApp().backUp()).isEqualTo(WRITE_FAILED)

        assertThat(provider.calls).containsExactly("query", "wt", "r", "w").inOrder()
        assertThat(document.readBytes()).isEqualTo(older)
        assertThat(hikeEntries()).containsExactly("hikes/1/hike.json", "hikes/2/hike.json")
    }

    @Test
    fun aCompleteBackupThatArrivesDuringPlainWriteSyncSurvivesEvenIfSyncFails() = runTest {
        writeTwoHikes()
        val incoming = document.readBytes()
        provider.listed = "My Hikes.zip" to 0L
        provider.keepsTailOnPlainWrite = true
        provider.onCall = { mode -> if (mode == "wt") throw UnsupportedOperationException() }
        for (syncFails in listOf(false, true)) {
            document.writeBytes(byteArrayOf())
            provider.calls.clear()
            val phone = launchApp(
                fsync = {
                    document.writeBytes(incoming)
                    if (syncFails) throw ErrnoException("fsync", OsConstants.EIO)
                }
            )

            assertThat(phone.backUp()).isEqualTo(WRITE_FAILED)

            assertThat(provider.calls).containsExactly("query", "wt", "r", "w").inOrder()
            assertThat(document.readBytes()).isEqualTo(incoming)
            assertThat(hikeEntries()).containsExactly("hikes/1/hike.json", "hikes/2/hike.json")
            assertSaysNothingAtLaunch()
        }
    }

    @Test
    fun aPlainWriteWhoseUriNowNamesAnotherBackupFailsAndKeepsThatBackup() = runTest {
        writeTwoHikes()
        val incoming = document.readBytes()
        provider.listed = "My Hikes.zip" to 0L
        provider.keepsTailOnPlainWrite = true
        provider.onCall = { mode -> if (mode == "wt") throw UnsupportedOperationException() }
        for (syncFails in listOf(false, true)) {
            provider.document = temp.newFile()
            provider.calls.clear()
            val phone = launchApp(
                fsync = {
                    provider.document = document
                    if (syncFails) throw ErrnoException("fsync", OsConstants.EIO)
                }
            )

            assertThat(phone.backUp()).isEqualTo(WRITE_FAILED)

            val expected = listOf("query", "wt", "r", "w")
            assertThat(provider.calls).isEqualTo(if (syncFails) expected else expected + "r")
            assertThat(document.readBytes()).isEqualTo(incoming)
            assertThat(hikeEntries()).containsExactly("hikes/1/hike.json", "hikes/2/hike.json")
        }
    }

    @Test
    fun aPlainWriteCannotConfirmDifferentBytesOfTheSameLengthOrAnUnreadableResult() = runTest {
        provider.listed = "My Hikes.zip" to 0L
        provider.keepsTailOnPlainWrite = true
        for (unreadable in listOf(false, true)) {
            document.writeBytes(byteArrayOf())
            var synced = false
            provider.calls.clear()
            provider.onCall = { mode ->
                val cannotReadPublishedFile = mode == "r" && synced && unreadable
                if (mode == "wt" || cannotReadPublishedFile) throw UnsupportedOperationException()
            }
            val phone = launchApp(
                fsync = {
                    synced = true
                    if (!unreadable) document.writeBytes(document.readBytes().reversedArray())
                }
            )

            assertThat(phone.backUp()).isEqualTo(WRITE_FAILED)

            assertThat(provider.calls).containsExactly("query", "wt", "r", "w", "r").inOrder()
            assertThat(document.exists()).isTrue()
        }
    }

    @Test
    fun aFailedOrCancelledPlainWriteNeverDeletesTheDestination() = runTest {
        writeTwoHikes()
        val incoming = document.readBytes()
        provider.listed = "My Hikes.zip" to 0L
        provider.keepsTailOnPlainWrite = true
        provider.onCall = { mode -> if (mode == "wt") throw UnsupportedOperationException() }
        for (replacement in listOf(true, false)) {
            for (cancelled in listOf(false, true)) {
                val partial = temp.newFile()
                provider.document = partial
                provider.calls.clear()
                val phone = launchApp(
                    fsync = { error("A partial backup must not be synced") },
                    duringWrite = {
                        if (replacement) provider.document = document
                        if (cancelled) throw CancellationException("Cancelled")
                        throw IOException("Write failed")
                    }
                )

                if (cancelled) {
                    val failure = runCatching { phone.backup.backUp(TestDocumentsProvider.URI) }.exceptionOrNull()
                    assertThat(failure).isInstanceOf(CancellationException::class.java)
                    assertThat(failure).hasMessageThat().isEqualTo("Cancelled")
                } else {
                    assertThat(phone.backUp()).isEqualTo(WRITE_FAILED)
                }

                assertThat(provider.calls).containsExactly("query", "wt", "r", "w").inOrder()
                assertThat(partial.exists()).isTrue()
                assertThat(document.readBytes()).isEqualTo(incoming)
                if (replacement) assertThat(hikeEntries()).containsExactly("hikes/1/hike.json", "hikes/2/hike.json")
                assertSaysNothingAtLaunch()
            }
        }
    }

    @Test
    fun aPartialPlainWriteKeepsTheFileAndTheOriginalCancellationWithoutReadingAgain() = runTest {
        provider.listed = "My Hikes.zip" to 0L
        provider.keepsTailOnPlainWrite = true
        for (timesOut in listOf(false, true)) {
            document.writeBytes(byteArrayOf())
            var failed = false
            provider.onCall = { mode ->
                if (mode == "wt") throw UnsupportedOperationException()
                if (failed && mode == "r") throw CancellationException("Read cancelled")
            }
            val phone = launchApp(
                storing = if (timesOut) justTooLate() else StandardTestDispatcher(testScheduler).asExecutor(),
                duringWrite = {
                    failed = true
                    throw CancellationException("Write cancelled")
                }
            )

            val failure = runCatching { phone.backup.backUp(TestDocumentsProvider.URI) }.exceptionOrNull()

            assertThat(failure).isInstanceOf(CancellationException::class.java)
            assertThat(failure).hasMessageThat().isEqualTo("Write cancelled")
            assertThat(document.length()).isGreaterThan(0L)
            assertThat(provider.calls).doesNotContain("delete")
        }
    }

    @Test
    fun aPlainWriteThatRunsOutOfSpaceIsKeptEvenWithoutAReplacement() = runTest {
        provider.listed = "My Hikes.zip" to 0L
        provider.keepsTailOnPlainWrite = true
        provider.onCall = { mode -> if (mode == "wt") throw UnsupportedOperationException() }
        val phone = launchApp(fsync = { throw ErrnoException("fsync", OsConstants.ENOSPC) })

        assertThat(phone.backUp()).isEqualTo(WRITE_FAILED)

        assertThat(document.exists()).isTrue()
        assertThat(provider.calls).doesNotContain("delete")
    }

    @Test
    fun aTruncatingReplacementLeavesOnlyTheNewHikesEvenWhenThereAreNone() = runTest {
        writeTwoHikes()
        val phone = launchApp()
        phone.importHike()
        provider.listed = "My Hikes.zip" to document.length()

        assertThat(phone.backUp()).isEqualTo(BACKED_UP_ONE)
        assertThat(hikeEntries()).containsExactly("hikes/1/hike.json")

        provider.listed = "My Hikes.zip" to document.length()
        assertThat(launchApp().backUp()).isEqualTo(LibraryBackupOutcome.BackedUp(hikeCount = 0, photoCount = 0))
        assertThat(hikeEntries()).isEmpty()
    }

    private suspend fun TestScope.writeTwoHikes() {
        val source = launchApp()
        source.importHike()
        source.repository.importGpxBytes(TestFixtures.thumseeWalkThenDriveGpxBytes(), "Second.gpx")
        assertThat(source.backUp()).isEqualTo(LibraryBackupOutcome.BackedUp(hikeCount = 2, photoCount = 0))
        assertThat(hikeEntries()).containsExactly("hikes/1/hike.json", "hikes/2/hike.json")
    }

    // Read the central directory independently of the app’s streaming reader.
    private fun hikeEntries(): List<String> = ZipFile(checkNotNull(provider.document)).use { zip ->
        zip.entries().asSequence().map { it.name }.filter { it.endsWith("/hike.json") }.toList()
    }

    /** Nothing can cancel the cleanup, so a provider slow to answer there would hold up the next backup too. */
    @Test
    fun theCleanupAsksNothingMoreAboutAFileAlreadyListedAsHoldingSomething() = runTest {
        val phone = launchApp()
        phone.importHike()
        document.writeText("An older backup")
        provider.listed = "My Hikes.zip" to document.length()
        provider.onCall = { check(provider.calls == listOf("query")) { "Answers only once" } }

        assertThat(phone.backUp()).isEqualTo(WRITE_FAILED)

        assertThat(provider.calls).containsExactly("query", "wt").inOrder()
        assertThat(document.readText()).isEqualTo("An older backup")
        assertSaysNothingAtLaunch()
    }

    @Test
    fun aBackupWhoseFileFailsWhileItIsWrittenIsAFailedWriteAndDeletesIt() = runTest {
        val phone = launchApp()
        phone.importHike()
        for (failure in TestDocumentsProvider.failures()) {
            document.writeText("An older backup")
            shadowOf(context.contentResolver).registerOutputStreamSupplier(Uri.parse(TestDocumentsProvider.URI)) {
                object : FilterOutputStream(document.outputStream()) {
                    override fun write(bytes: ByteArray, offset: Int, length: Int) = throw failure
                }
            }

            assertThat(phone.backUp()).isEqualTo(WRITE_FAILED)

            assertThat(document.exists()).isFalse()
            assertSaysNothingAtLaunch()
        }
    }

    /** A phone that fills up takes every byte, and says that it had no room only when it is asked to sync them. */
    @Test
    fun aBackupThatTheStorageHadNoRoomForIsAFailedWriteAndDeletesIt() = runTest {
        val phone = launchApp(fsync = { throw ErrnoException("fsync", OsConstants.ENOSPC) })
        phone.importHike()
        for (older in listOf("", "An older backup")) {
            document.writeText(older)
            provider.listed = "My Hikes.zip" to older.length.toLong()

            assertThat(phone.backUp()).isEqualTo(WRITE_FAILED)

            assertThat(document.exists()).isFalse()
            assertSaysNothingAtLaunch()
        }
    }

    /** By the time the failure is cleaned up nothing holds the file any more, and it is whole. */
    @Test
    fun aBackupStoredJustAfterTheTimeRanOutIsAFailedWriteAndKeepsTheFile() = runTest {
        val phone = launchApp(storing = justTooLate())
        phone.importHike()

        assertThat(phone.backUp()).isEqualTo(WRITE_FAILED)

        assertThat(provider.calls).containsExactly("query", "wt").inOrder()
        assertThat(phone.restore()).isEqualTo(NOTHING_NEW)
        assertSaysNothingAtLaunch()
    }

    @Test
    fun aBackupToAFileThatAnEarlierOneStillHoldsIsAFailedWriteAndChangesNothing() = runTest {
        val phone = launchApp(storing = {})
        phone.importHike()
        assertThat(phone.backUp()).isEqualTo(WRITE_FAILED)
        val earlier = document.readBytes()
        provider.calls.clear()

        assertThat(phone.backUp()).isEqualTo(WRITE_FAILED)

        assertThat(provider.calls).containsExactly("query")
        assertThat(document.readBytes()).isEqualTo(earlier)
        assertSaysNothingAtLaunch()
    }

    /** Storing a file that is deleted next could take long, and fail in a way that hides what went wrong. */
    @Test
    fun aBackupThatCannotBeFinishedSaysWhyAndIsDeletedWithoutBeingStored() = runTest {
        var isSynced = false
        val phone = launchApp(fsync = { isSynced = true })
        phone.importHike()
        // An empty file is written straight away. The library outgrows a backup after it was measured.
        provider.listed = "My Hikes.zip" to 0L
        provider.onCall = { call ->
            if (call == "wt") phone.backup.archiveLimits = LibraryArchiveLimits(maxHikeRecordBytes = 1)
        }

        assertThat(phone.backUp()).isEqualTo(TOO_LARGE)

        assertThat(isSynced).isFalse()
        assertThat(document.exists()).isFalse()
        assertSaysNothingAtLaunch()
    }

    @Test
    fun aBackupToAPipeIsFinishedThoughItCannotBeSynced() = runTest {
        val phone = launchApp(fsync = { throw ErrnoException("fsync", OsConstants.EINVAL) })
        phone.importHike()

        assertThat(phone.backUp()).isEqualTo(BACKED_UP_ONE)

        assertThat(phone.restore()).isEqualTo(NOTHING_NEW)
    }

    @Test
    fun aRestoreWhoseFileCannotBeOpenedIsUnreadableAndTheNextOneCanStart() = runTest {
        val phone = launchApp()
        phone.importHike()
        assertThat(phone.backUp()).isEqualTo(BACKED_UP_ONE)
        for (failure in TestDocumentsProvider.failures()) {
            provider.onCall = { throw failure }

            assertThat(phone.restore()).isEqualTo(UNREADABLE)

            assertSaysNothingAtLaunch()
        }

        provider.onCall = {}
        assertThat(phone.restore()).isEqualTo(NOTHING_NEW)
    }

    private suspend fun BackupTestPhone.backUp(): LibraryBackupOutcome {
        assertThat(backup.startBackup(TestDocumentsProvider.URI)).isTrue()
        return backup.finishedOutcome()
    }

    private suspend fun BackupTestPhone.restore(): LibraryBackupOutcome {
        assertThat(backup.startRestore(TestDocumentsProvider.URI)).isTrue()
        return backup.finishedOutcome()
    }

    private suspend fun BackupTestPhone.importHike() {
        repository.importGpxBytes(TestFixtures.thumseeLoopFastGpxBytes(), "Only.gpx")
    }

    private fun TestScope.assertSaysNothingAtLaunch() {
        val next = launchApp()
        next.backup.checkUnfinished()
        runCurrent()
        assertThat(next.backup.state.value).isEqualTo(LibraryBackupState.Idle)
    }

    private fun TestScope.launchApp(
        storing: Executor = StandardTestDispatcher(testScheduler).asExecutor(),
        fsync: (FileDescriptor) -> Unit = {},
        duringWrite: (() -> Nothing)? = null
    ): BackupTestPhone {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val documents = ExportDocumentWriter(context, dispatcher, storing, fsync)
        val io = AndroidLibraryArchiveFileIo(context, dispatcher, documents)
        val fileIo = if (duringWrite == null) {
            io
        } else {
            object : LibraryArchiveFileIo by io {
                override suspend fun <T> write(
                    uriString: String,
                    listedEmpty: Boolean,
                    onCleanupAllowed: (Boolean) -> Unit,
                    block: suspend (OutputStream) -> T
                ): T = io.write(uriString, listedEmpty, onCleanupAllowed) { output ->
                    val failing = object : FilterOutputStream(output) {
                        override fun write(bytes: ByteArray, offset: Int, length: Int) {
                            out.write(bytes, offset, length)
                            duringWrite()
                        }
                    }
                    block(failing)
                }
            }
        }
        return BackupTestPhone(
            context,
            dispatcher,
            fileIo,
            applicationScope = this,
            LibraryStorage.Durable
        ).also(phones::add)
    }

    private companion object {
        val WRITE_FAILED =
            LibraryBackupOutcome.Failed(LibraryBackupOperation.BACK_UP, LibraryBackupFailure.WRITE_FAILED)
        val TOO_LARGE = LibraryBackupOutcome.Failed(LibraryBackupOperation.BACK_UP, LibraryBackupFailure.TOO_LARGE)
        val UNREADABLE = LibraryBackupOutcome.Failed(LibraryBackupOperation.RESTORE, LibraryBackupFailure.UNREADABLE)
        val BACKED_UP_ONE = LibraryBackupOutcome.BackedUp(hikeCount = 1, photoCount = 0)
        val NOTHING_NEW =
            LibraryBackupOutcome.Restored(restoredHikeCount = 0, alreadyPresentCount = 1, unreadableCount = 0)
    }
}
