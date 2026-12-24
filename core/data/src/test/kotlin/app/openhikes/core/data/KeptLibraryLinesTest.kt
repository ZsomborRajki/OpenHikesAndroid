package app.openhikes.core.data

import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.model.GeoCoordinate
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.CRC32
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A hike's line on disk: whole and of the route asked for, or not there; and gone with its hike. */
class KeptLibraryLinesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var directory: File
    private val route = ByteArray(32) { it.toByte() }
    private val editedRoute = ByteArray(32) { (it + 1).toByte() }
    private val line = listOf(
        listOf(GeoCoordinate(47.123456789012345, 12.000000000000002), GeoCoordinate(-90.0, 180.0)),
        listOf(GeoCoordinate(47.2, 12.1), GeoCoordinate(47.3, 12.2), GeoCoordinate(47.4, -179.99999999999997))
    )

    @Before
    fun setUp() {
        directory = File(folder.root, KeptLibraryLines.DIRECTORY_NAME)
    }

    @Test
    fun aLineIsReadBackExactlyForItsOwnRouteOnly() = runTest {
        lines().keep(RIDGE, route, line) { true }

        val nextLaunch = lines()
        assertThat(nextLaunch.read(mapOf(RIDGE to route, LAKE to route))).containsExactly(RIDGE, line)
        assertThat(nextLaunch.read(mapOf(RIDGE to editedRoute))).isEmpty()

        nextLaunch.keep(RIDGE, editedRoute, line.take(1)) { true }
        assertThat(lines().read(mapOf(RIDGE to editedRoute))).containsExactly(RIDGE, line.take(1))
        assertThat(files()).hasSize(1)
    }

    @Test
    fun aFileDamagedAnywhereOrCutShortReadsAsNotThere() = runTest {
        lines().keep(RIDGE, route, line) { true }
        val file = files().single()
        val whole = file.readBytes()

        for (index in whole.indices) {
            file.writeBytes(whole.copyOf().also { it[index] = (it[index] + 1).toByte() })
            assertThat(lines().read(mapOf(RIDGE to route))).isEmpty()
        }
        for (length in whole.indices) {
            file.writeBytes(whole.copyOf(length))
            assertThat(lines().read(mapOf(RIDGE to route))).isEmpty()
        }
        file.writeBytes(whole)
        assertThat(lines().read(mapOf(RIDGE to route))).containsExactly(RIDGE, line)
    }

    /** As a file written by another version of the app would be, whose checksum is right all the same. */
    @Test
    fun aWholeFileWhoseContentDoesNotAddUpReadsAsNotThere() = runTest {
        lines().keep(RIDGE, route, line) { true }
        val file = files().single()
        val whole = file.readBytes()
        val firstCount = route.size

        for (count in listOf(Int.MAX_VALUE, Int.MIN_VALUE, -1, 0, 1, 3, 100)) {
            file.writeBytes(resealed(whole) { putInt(firstCount, count) })
            assertThat(lines().read(mapOf(RIDGE to route))).isEmpty()
        }
        for (latitude in listOf(Double.NaN, Double.POSITIVE_INFINITY, 90.1)) {
            file.writeBytes(resealed(whole) { putDouble(firstCount + Int.SIZE_BYTES, latitude) })
            assertThat(lines().read(mapOf(RIDGE to route))).isEmpty()
        }
        for (extra in 1..Double.SIZE_BYTES) {
            file.writeBytes(resealed(whole.copyOf(whole.size + extra)) {})
            assertThat(lines().read(mapOf(RIDGE to route))).isEmpty()
        }
        file.writeBytes(resealed(whole) {})
        assertThat(lines().read(mapOf(RIDGE to route))).containsExactly(RIDGE, line)
    }

    @Test
    fun aLineThatCannotBeWrittenIsNoError() = runTest {
        // A plain file where the folder should be refuses every write, as a full phone does.
        directory.writeText("in the way")

        lines().keep(RIDGE, route, line) { true }

        assertThat(lines().read(mapOf(RIDGE to route))).isEmpty()
    }

    @Test
    fun aDeletedHikeLosesItsLineAndTheOthersKeepTheirs() = runTest {
        val lines = lines()
        lines.keep(RIDGE, route, line) { true }
        lines.keep(LAKE, route, line) { true }
        lines.keep("../../databases/pass", route, line) { true }

        lines.forget(RIDGE)

        assertThat(lines.read(mapOf(RIDGE to route, LAKE to route))).containsExactly(LAKE, line)
        assertThat(folder.root.walk().filter { it.isFile }.map { it.parentFile }.toSet()).containsExactly(directory)

        lines.forgetAllBut(setOf(RIDGE))
        assertThat(files()).isEmpty()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aLineThinnedWhileItsHikeWasDeletedIsNotKept() = runTest {
        val lines = lines()
        var isInLibrary = true
        val asked = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Unit>()

        // The library is asked just before the deletion and answers just after it.
        val keeping = launch {
            lines.keep(RIDGE, route, line) {
                val isThere = isInLibrary
                asked.complete(Unit)
                answer.await()
                isThere
            }
        }
        asked.await()
        isInLibrary = false
        val deletion = async { lines.forget(RIDGE) }
        runCurrent()
        answer.complete(Unit)
        keeping.join()
        deletion.await()
        assertThat(files()).isEmpty()

        // And after it, the hike is not there to keep a line for.
        lines.keep(RIDGE, route, line) { isInLibrary }
        assertThat(files()).isEmpty()
    }

    @Test
    fun aTemporaryLaunchNeitherReadsNorWritesNorDeletesALine() = runTest {
        lines().keep(RIDGE, route, line) { true }
        val before = files().single().readBytes()

        val temporary = lines(LibraryStorage { LibraryStorageState.TEMPORARY })
        assertThat(temporary.read(mapOf(RIDGE to route))).isEmpty()
        temporary.keep(RIDGE, editedRoute, line.take(1)) { true }
        temporary.keep(LAKE, route, line) { true }
        temporary.forget(RIDGE)
        temporary.forgetAllBut(emptySet())

        assertThat(files().single().readBytes()).isEqualTo(before)
        assertThat(lines().read(mapOf(RIDGE to route))).containsExactly(RIDGE, line)
    }

    @Test
    fun theHikerCanHaveEveryLineDeletedOnATemporaryLaunchToo() = runTest {
        val temporary = lines(LibraryStorage { LibraryStorageState.TEMPORARY })
        assertThat(temporary.deleteAll()).isTrue()
        lines().keep(RIDGE, route, line) { true }

        assertThat(temporary.deleteAll()).isTrue()

        assertThat(directory.exists()).isFalse()
        lines().keep(LAKE, route, line) { true }
        assertThat(lines().read(mapOf(LAKE to route))).containsExactly(LAKE, line)
    }

    /** [bytes] with a [change] made to them, under a checksum that is right for what they hold now. */
    private fun resealed(bytes: ByteArray, change: ByteBuffer.() -> Unit): ByteArray {
        val end = bytes.size - Long.SIZE_BYTES
        val buffer = ByteBuffer.wrap(bytes.copyOf()).apply(change)
        val checksum = CRC32().apply {
            update(KeptLibraryLines.FORMAT_VERSION)
            update(buffer.array(), 0, end)
        }
        return buffer.putLong(end, checksum.value).array()
    }

    private fun TestScope.lines(libraryStorage: LibraryStorage = LibraryStorage.Durable) = KeptLibraryLines(
        directory = directory,
        libraryStorage = libraryStorage,
        ioDispatcher = StandardTestDispatcher(testScheduler)
    )

    private fun files(): List<File> = directory.listFiles().orEmpty().toList()

    private companion object {
        const val RIDGE = "ridge"
        const val LAKE = "lake"
    }
}
