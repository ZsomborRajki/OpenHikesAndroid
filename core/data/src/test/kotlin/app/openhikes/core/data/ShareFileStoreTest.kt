package app.openhikes.core.data

import app.openhikes.core.common.photos.HikeArchiveTooLargeException
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ShareFileStoreTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val clock = TestClock(SHARED_AT_MILLIS)

    @Test
    fun eachShareIsItsOwnFileNamedForTheHike() = runTest {
        val store = store()

        val first = store.write(GPX_NAME, GPX_MIME) { it.write("first".toByteArray()) }.getOrThrow()
        val second = store.write(GPX_NAME, GPX_MIME) { it.write("second".toByteArray()) }.getOrThrow()

        assertThat(first.file.name).isEqualTo(GPX_NAME)
        assertThat(first.displayName).isEqualTo(GPX_NAME)
        assertThat(first.mimeType).isEqualTo(GPX_MIME)
        assertThat(first.file.parentFile?.parentFile).isEqualTo(shareRoot)
        assertThat(second.file).isNotEqualTo(first.file)
        assertThat(first.file.readText()).isEqualTo("first")
        assertThat(second.file.readText()).isEqualTo("second")
    }

    @Test
    fun cancelingAnUnsharedCopyOnlyRemovesThatCopy() = runTest {
        val store = store()
        val previous = store.write(GPX_NAME, GPX_MIME) { it.write(1) }.getOrThrow()
        val canceled = store.write(GPX_NAME, GPX_MIME) { it.write(2) }.getOrThrow()

        store.discard(canceled)

        assertThat(canceled.file.parentFile?.exists()).isFalse()
        assertThat(previous.file.readBytes()).isEqualTo(byteArrayOf(1))
    }

    @Test
    fun cancellationBeforeReceivingPreparedShareRemovesCompletedCopy() = runTest {
        val previous = store().write(GPX_NAME, GPX_MIME) { it.write(1) }.getOrThrow()
        lateinit var preparation: Job
        val store = ShareFileStore(
            shareRoot = { shareRoot },
            clock = clock,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            onWritten = { preparation.cancel() }
        )

        preparation = launch { store.write(GPX_NAME, GPX_MIME) { it.write(2) } }
        preparation.join()

        assertThat(preparation.isCancelled).isTrue()
        assertThat(shareRoot.listFiles().orEmpty().toList()).containsExactly(previous.file.parentFile)
        assertThat(previous.file.readBytes()).isEqualTo(byteArrayOf(1))
    }

    @Test
    fun aNewShareSweepsTheFilesOfSharesPastTheirRetention() = runTest {
        val store = store()
        val old = store.write("Old.gpx", GPX_MIME) { it.write(1) }.getOrThrow()
        clock.advanceBy(HALF_RETENTION)
        val recent = store.write("Recent.gpx", GPX_MIME) { it.write(2) }.getOrThrow()
        val stray = File(shareRoot, "not-a-share").apply { mkdirs() }

        clock.advanceBy(HALF_RETENTION)
        val latest = store.write("Latest.gpx", GPX_MIME) { it.write(3) }.getOrThrow()

        assertThat(old.file.parentFile?.exists()).isFalse()
        assertThat(stray.exists()).isFalse()
        assertThat(recent.file.exists()).isTrue()
        assertThat(latest.file.exists()).isTrue()
    }

    @Test
    fun aShareFromBeforeTheClockWasTurnedBackIsKeptForItsRetentionEitherWay() = runTest {
        val store = store()
        val written = store.write(GPX_NAME, GPX_MIME) { it.write(1) }.getOrThrow()

        clock.set(Instant.ofEpochMilli(SHARED_AT_MILLIS - Duration.ofMinutes(10).toMillis()))
        store.write(GPX_NAME, GPX_MIME) { it.write(2) }.getOrThrow()
        assertThat(written.file.exists()).isTrue()

        clock.set(Instant.ofEpochMilli(SHARED_AT_MILLIS - 2 * ShareFileStore.RETENTION_MILLIS))
        store.write(GPX_NAME, GPX_MIME) { it.write(3) }.getOrThrow()
        assertThat(written.file.exists()).isFalse()
    }

    @Test
    fun storageUpkeepSweepsExpiredSharesWithoutWritingOne() = runTest {
        val store = store()
        val old = store.write("Old.gpx", GPX_MIME) { it.write(1) }.getOrThrow()
        clock.advanceBy(Duration.ofMillis(ShareFileStore.RETENTION_MILLIS).minusMinutes(10))
        val recent = store.write("Recent.gpx", GPX_MIME) { it.write(2) }.getOrThrow()

        clock.advanceBy(Duration.ofMinutes(20))
        store.sweepExpired()

        assertThat(old.file.parentFile?.exists()).isFalse()
        assertThat(recent.file.exists()).isTrue()
        assertThat(shareRoot.listFiles().orEmpty()).hasLength(1)
    }

    @Test
    fun anAppWaitingADayOutOfSignalCanStillReadTheCopy() = runTest {
        val store = store()
        val shared = store.write(GPX_NAME, GPX_MIME) { it.write(1) }.getOrThrow()

        // A mail draft sent that evening, or an upload queued until the hike is back in coverage.
        clock.advanceBy(Duration.ofHours(12))
        store.sweepExpired()
        store.write("Later.gpx", GPX_MIME) { it.write(2) }.getOrThrow()

        assertThat(shared.file.readBytes()).isEqualTo(byteArrayOf(1))
    }

    @Test
    fun theSweepRemovesLinksWithoutFollowingThemOutOfTheShareFolder() = runTest {
        val store = store()
        val outside = File(temporaryFolder.root, "library").apply { mkdirs() }
        val original = File(outside, "original.jpeg").apply { writeBytes(byteArrayOf(7)) }
        val shared = store.write(GPX_NAME, GPX_MIME) { it.write(1) }.getOrThrow()
        val linkedFolder = Files.createSymbolicLink(File(shareRoot, "0-linked").toPath(), outside.toPath())
        val linkedFile = Files.createSymbolicLink(
            File(shared.file.parentFile, "original.jpeg").toPath(),
            original.toPath()
        )

        clock.advanceBy(Duration.ofMillis(2 * ShareFileStore.RETENTION_MILLIS))
        store.sweepExpired()

        assertThat(Files.exists(linkedFolder, LinkOption.NOFOLLOW_LINKS)).isFalse()
        assertThat(Files.exists(linkedFile, LinkOption.NOFOLLOW_LINKS)).isFalse()
        assertThat(shareRoot.listFiles().orEmpty()).isEmpty()
        assertThat(original.readBytes()).isEqualTo(byteArrayOf(7))
    }

    @Test
    fun aFailedWriteLeavesNothingBehind() = runTest {
        val store = store()

        val result = store.write(GPX_NAME, GPX_MIME) { output ->
            output.write("partial".toByteArray())
            throw IOException("Disk full")
        }

        assertThat(result.exceptionOrNull()).isInstanceOf(IOException::class.java)
        assertThat(shareRoot.listFiles().orEmpty()).isEmpty()

        val tooLarge = store.write("Archive.zip", "application/zip") { output ->
            output.write("partial-zip".toByteArray())
            throw HikeArchiveTooLargeException("Archive over limit")
        }

        assertThat(tooLarge.exceptionOrNull()).isInstanceOf(HikeArchiveTooLargeException::class.java)
        assertThat(shareRoot.walkTopDown().filter { it.isFile }.toList()).isEmpty()
        assertThat(shareRoot.listFiles().orEmpty()).isEmpty()
    }

    @Test
    fun refusesAnythingButABareFileName() = runTest {
        val store = store()

        for (name in listOf("", " ", ".", "..", "../escape.gpx", "nested/hike.gpx", "back\\slash.gpx")) {
            val result = store.write(name, GPX_MIME) { it.write(1) }
            assertThat(result.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)
        }
        assertThat(temporaryFolder.root.walk().filter { it.isFile }.toList()).isEmpty()
    }

    private val shareRoot: File
        get() = File(temporaryFolder.root, ShareFileStore.HIKES_DIR)

    private fun TestScope.store() = ShareFileStore(
        shareRoot = { shareRoot },
        clock = clock,
        ioDispatcher = StandardTestDispatcher(testScheduler)
    )

    private companion object {
        const val SHARED_AT_MILLIS = 1_780_000_000_000L
        const val GPX_NAME = "Thumsee Loop-2026-06-12.gpx"
        const val GPX_MIME = "application/gpx+xml"
        val HALF_RETENTION: Duration = Duration.ofMillis(ShareFileStore.RETENTION_MILLIS / 2)
    }
}
