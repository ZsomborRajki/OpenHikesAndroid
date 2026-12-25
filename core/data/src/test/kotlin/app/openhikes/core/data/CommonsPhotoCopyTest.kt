package app.openhikes.core.data

import app.openhikes.core.model.HikeId
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CommonsPhotoCopyTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    /**
     * Spelled out, not worked out again: photos already on hikes carry ids made this way, and one made
     * any other way would attach each of them a second time.
     */
    @Test
    fun aPhotosIdOnAHikeNeverChanges() {
        assertThat(CommonsPhotoCopy.stablePhotoId(HikeId("hike-1"), "commons:4242"))
            .isEqualTo("c1caf482-9695-3904-9982-1ca291e29f3a")
    }

    @Test
    fun theSamePhotoOnAnotherHikeAndAnotherPhotoOnThisHikeAreOtherPhotos() {
        val ids = listOf(
            CommonsPhotoCopy.stablePhotoId(HikeId("hike-1"), "commons:4242"),
            CommonsPhotoCopy.stablePhotoId(HikeId("hike-2"), "commons:4242"),
            CommonsPhotoCopy.stablePhotoId(HikeId("hike-1"), "commons:4243")
        )

        assertThat(ids).containsNoDuplicates()
    }

    @Test
    fun aStagedDownloadIsReadBackOnlyWhenItIsAnImage() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val image = temporaryFolder.newFile("image").apply { writeBytes(jpeg) }
        val page = temporaryFolder.newFile("page").apply { writeText("<html>busy</html>") }

        val staged = CommonsPhotoCopy.readStaged(image.path)

        assertThat(staged?.bytes).isEqualTo(jpeg)
        assertThat(staged?.extension).isEqualTo("jpeg")
        assertThat(CommonsPhotoCopy.readStaged(page.path)).isNull()
        assertThat(CommonsPhotoCopy.readStaged(File(temporaryFolder.root, "gone").path)).isNull()
        assertThat(CommonsPhotoCopy.readStaged(temporaryFolder.root.path)).isNull()
        assertThat(CommonsPhotoCopy.readStaged(null)).isNull()
    }
}
