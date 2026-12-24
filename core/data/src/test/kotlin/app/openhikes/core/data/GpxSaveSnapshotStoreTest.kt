package app.openhikes.core.data

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.FileNotFoundException
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class GpxSaveSnapshotStoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun cleansUpAfterPartialWriteAndAfterCloseFailureThenRetriesACompleteGpx() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cache = temp.newFolder("staged")
        val store = store(cache, dispatcher)
        val target = temp.newFile("route.gpx")
        val uri = Uri.fromFile(target)
        val resolver = shadowOf(context.contentResolver)
        var bytesAtFailure = 0L
        resolver.registerOutputStreamSupplier(uri) {
            object : FilterOutputStream(target.outputStream()) {
                override fun write(bytes: ByteArray, offset: Int, length: Int) {
                    out.write(bytes, offset, minOf(length, 17))
                    bytesAtFailure = target.length()
                    throw IOException("Storage full")
                }
            }
        }
        store.prepare(hike, FIRST).getOrThrow()
        assertThat(store.write(FIRST, uri.toString()).exceptionOrNull()).hasMessageThat().isEqualTo("Storage full")
        assertThat(bytesAtFailure).isEqualTo(17)
        assertThat(target.exists()).isFalse()
        assertThat(cache.list()).isEmpty()

        resolver.registerOutputStreamSupplier(uri) {
            object : FilterOutputStream(target.outputStream()) {
                override fun close() {
                    super.close()
                    bytesAtFailure = target.length()
                    throw IOException("Could not commit")
                }
            }
        }
        store.prepare(hike, SECOND).getOrThrow()
        assertThat(store.write(SECOND, uri.toString()).exceptionOrNull()).hasMessageThat().isEqualTo("Could not commit")
        assertThat(bytesAtFailure).isGreaterThan(17)
        assertThat(target.exists()).isFalse()
        assertThat(cache.list()).isEmpty()

        val retry = temp.newFile("retry.gpx").apply { writeText("x".repeat(4_000)) }
        val name = store.prepare(hike, THIRD).getOrThrow()
        assertThat(name.fileName).startsWith("Spring Ridge-")
        assertThat(name.exceedsImportLimits).isFalse()
        // A fresh cache reader (as after process recreation) uses the file made before picking.
        store(cache, dispatcher).write(THIRD, Uri.fromFile(retry).toString()).getOrThrow()
        val parsed = (GpxParser.parseSingle(retry.readBytes()) as GpxParseResult.Success).value
        assertThat(parsed.route.map { it.boundary }).contains(RouteBoundary.PAUSED)
        assertThat(parsed.route).hasSize(4)
        assertThat(parsed.places.map { it.name }).containsExactly("Spring & Fountain")
        assertThat(retry.readText()).endsWith("</gpx>\n")
        assertThat(cache.list()).isEmpty()
    }

    @Test
    fun cancellationBeforeReceivingPreparedSnapshotRemovesCompletedCopy() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cache = temp.newFolder("staged")
        val previous = File(cache, "$SECOND.gpx").apply { writeText("another export") }
        val snapshot = File(cache, "$FIRST.gpx")
        lateinit var preparation: Job
        val clock = object : OpenHikesClock {
            override fun now(): Instant {
                // Queue cancellation after the disk preparation and before its caller resumes.
                launch {
                    assertThat(snapshot.readText()).endsWith("</gpx>\n")
                    preparation.cancel()
                }
                return Instant.ofEpochMilli(100_000L)
            }
        }
        val store = GpxSaveSnapshotStore(cache, clock, dispatcher, AndroidPhotoFileIo(context, dispatcher))

        preparation = launch { store.prepare(hike, FIRST) }
        preparation.join()

        assertThat(preparation.isCancelled).isTrue()
        assertThat(snapshot.exists()).isFalse()
        assertThat(previous.readText()).isEqualTo("another export")
    }

    @Test
    fun refusingToOpenAnExistingFilePreservesItsBytes() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = store(temp.newFolder("staged"), dispatcher)
        val target = temp.newFile("existing.gpx").apply { writeText("previous file") }
        val uri = Uri.fromFile(target)
        shadowOf(context.contentResolver).registerOutputStreamSupplier(uri) {
            throw FileNotFoundException("Provider refused the open")
        }
        store.prepare(hike, FIRST).getOrThrow()

        assertThat(store.write(FIRST, uri.toString()).isFailure).isTrue()
        assertThat(target.readText()).isEqualTo("previous file")
    }

    @Test
    fun unsupportedWriteModeFailsAndOnlyCleansUpTheEmptyDestination() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = store(temp.newFolder("staged"), dispatcher)
        val empty = temp.newFile("new.gpx")
        val existing = temp.newFile("existing.gpx").apply { writeText("previous file") }
        val failure = UnsupportedOperationException("Provider refused the truncating write mode")

        for ((requestId, target) in listOf(FIRST to empty, SECOND to existing)) {
            val uri = Uri.fromFile(target)
            shadowOf(context.contentResolver).registerOutputStreamSupplier(uri) { throw failure }
            store.prepare(hike, requestId).getOrThrow()

            val error = store.write(requestId, uri.toString()).exceptionOrNull()
            assertThat(error).isInstanceOf(IOException::class.java)
            assertThat(generateSequence(error) { it.cause }.last()).isSameInstanceAs(failure)
        }

        assertThat(empty.exists()).isFalse()
        assertThat(existing.readText()).isEqualTo("previous file")
    }

    @Test
    fun anExpiredSnapshotDeletesOnlyAConfirmedEmptyDocument() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = store(temp.newFolder("staged"), dispatcher)
        val empty = temp.newFile("new.gpx")
        val existing = temp.newFile("existing.gpx").apply { writeText("previous file") }

        for (destination in listOf(empty, existing)) {
            val result = store.write(FIRST, Uri.fromFile(destination).toString())
            assertThat(result.exceptionOrNull()).isInstanceOf(HikeExportSnapshotExpiredException::class.java)
        }

        assertThat(empty.exists()).isFalse()
        assertThat(existing.readText()).isEqualTo("previous file")
    }

    @Test
    fun aProviderThatRefusesCleanupStillReturnsFailure() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = store(temp.newFolder("staged"), dispatcher)
        val destination = Uri.parse("content://export-tests/refuses-delete.gpx")
        val provider = Robolectric.setupContentProvider(TestPictureProvider::class.java, "export-tests")
        val partial = temp.newFile("partial.gpx")
        provider.filesByPath["/refuses-delete.gpx"] = partial
        shadowOf(context.contentResolver).registerOutputStreamSupplier(destination) {
            object : OutputStream() {
                override fun write(value: Int) {
                    partial.writeText("partial data")
                    throw IOException("Storage full")
                }
            }
        }

        store.prepare(hike, FIRST).getOrThrow()
        val result = store.write(FIRST, destination.toString())

        assertThat(result.exceptionOrNull()).hasMessageThat().isEqualTo("Storage full")
        assertThat(partial.readText()).isEqualTo("partial data")
    }

    private fun store(cache: File, dispatcher: CoroutineDispatcher): GpxSaveSnapshotStore = GpxSaveSnapshotStore(
        root = cache,
        clock = TestClock(100_000L),
        ioDispatcher = dispatcher,
        documents = AndroidPhotoFileIo(context, dispatcher)
    )

    private val hike = Hike(
        id = HikeId("ridge"),
        title = "Spring Ridge",
        dateEpochMillis = 20_000L,
        distanceMeters = 200.0,
        route = listOf(
            RouteCoordinate(47.718, 12.830),
            RouteCoordinate(47.719, 12.831),
            RouteCoordinate(47.730, 12.850, boundary = RouteBoundary.PAUSED),
            RouteCoordinate(47.731, 12.851)
        ),
        places = listOf(
            TrailPoint("spring", HikeId("ridge"), GeoCoordinate(47.719, 12.831), name = "Spring & Fountain")
        )
    )

    private companion object {
        const val FIRST = "8127c27f-db07-4c63-ab8f-5370218a756e"
        const val SECOND = "9ddf64e8-422a-4bfc-a0e1-e7e72604cc19"
        const val THIRD = "97a93766-7e78-4410-90ac-c5ea709e21b1"
    }
}
