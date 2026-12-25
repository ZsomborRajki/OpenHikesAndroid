package app.openhikes.wear.trail

import app.openhikes.core.model.TileAddress
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileWatchMapPictureStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val square = TileAddress(16, 34_312, 23_036)
    private val directory by lazy { File(folder.root, FileWatchMapPictureStore.DIRECTORY) }

    private fun TestScope.store() = FileWatchMapPictureStore(directory, StandardTestDispatcher(testScheduler))

    @Test
    fun aPictureIsKeptUntilItIsDeleted() = runTest {
        val overview = TileAddress(12, 2_144, 1_439)
        assertThat(store().held()).isEmpty()

        assertThat(store().write(square, byteArrayOf(1, 2, 3))).isTrue()
        store().write(overview, byteArrayOf(4))
        store().write(square, byteArrayOf(5, 6))

        assertThat(store().held()).containsExactly(square, overview)
        assertThat(store().read(square)).isEqualTo(byteArrayOf(5, 6))

        store().delete(listOf(square))
        assertThat(store().held()).containsExactly(overview)
        assertThat(store().read(square)).isNull()
    }

    @Test
    fun aPictureHalfWrittenAndAFileThatIsNoneAreNotHeld() = runTest {
        directory.mkdirs()
        listOf("16-34312-23036.webp.tmp", "notes.webp", "1-9-9.webp", "16-1.webp").forEach {
            File(directory, it).writeText("x")
        }

        assertThat(store().held()).isEmpty()
        // What a crash left aside goes; a file that is not this store's stays.
        assertThat(directory.list()).asList().containsExactly("notes.webp", "1-9-9.webp", "16-1.webp")
    }

    @Test
    fun aPictureThatCannotBeWrittenIsSaidSo() = runTest {
        // A file where the directory belongs.
        directory.writeText("in the way")

        assertThat(store().write(square, byteArrayOf(1))).isFalse()
        assertThat(store().held()).isEmpty()
    }
}
