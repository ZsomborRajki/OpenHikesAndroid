package app.openhikes.core.common.storage

import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DirectorySyncTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun syncsADirectoryAndLeavesOneThatCannotBeSyncedAlone() {
        folder.newFile("kept")

        syncDirectory(folder.root)
        syncDirectory(File(folder.root, "missing"))

        assertThat(folder.root.list()).asList().containsExactly("kept")
    }
}
