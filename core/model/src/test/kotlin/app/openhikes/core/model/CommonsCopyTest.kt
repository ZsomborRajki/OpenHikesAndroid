package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CommonsCopyTest {
    private val hikeId = HikeId("hike")

    @Test
    fun readsTheFileNameAndCreditFromASavedCopy() {
        val photo = commonsPhoto(
            sourceUrl = "https://commons.wikimedia.org/wiki/File:Almbachklamm_%C3%9Cbergang_1.jpg",
            sha1 = "abc123"
        )

        assertThat(CommonsCopy.of(photo)).isEqualTo(
            CommonsCopy(
                fileTitle = "Almbachklamm_Übergang_1.jpg",
                fileSha1 = "abc123",
                author = "Clara Berg",
                licenseName = "CC BY-SA 4.0"
            )
        )
    }

    @Test
    fun neverTreatsTheHikersOwnPhotoOrAPlaceOnlyMarkerAsACopy() {
        val own = HikePhoto(id = "own", hikeId = hikeId, capturedAtEpochMillis = 1L)
        val placeOnly = commonsPhoto().copy(isPlaceOnly = true)
        val notAFilePage = commonsPhoto(sourceUrl = "https://commons.wikimedia.org/wiki/Category:Alps")
        val otherHost = commonsPhoto(sourceUrl = "https://example.org/wiki/File:Falls.jpg")
        val plainHttp = commonsPhoto(sourceUrl = "http://commons.wikimedia.org/wiki/File:Falls.jpg")

        assertThat(CommonsCopy.of(own)).isNull()
        assertThat(CommonsCopy.of(placeOnly)).isNull()
        assertThat(CommonsCopy.of(notAFilePage)).isNull()
        assertThat(CommonsCopy.of(otherHost)).isNull()
        assertThat(CommonsCopy.of(plainHttp)).isNull()
    }

    @Test
    fun aCopyWithItsHashIsTheCurrentRevisionOnlyWhileTheHashMatches() {
        val copy = CommonsCopy.of(commonsPhoto(sha1 = "ABC123"))!!

        assertThat(copy.revisionOf(credit(sha1 = "abc123"))).isEqualTo(CommonsCopy.Revision.Current)
        // A file overwritten since is downloaded as the revision the copy was saved from.
        assertThat(copy.revisionOf(credit(sha1 = "fff999"))).isEqualTo(CommonsCopy.Revision.Earlier("ABC123"))
    }

    @Test
    fun aLegacyCopyWithoutAHashIsDownloadedOnlyWhileItsCreditStillFits() {
        val copy = CommonsCopy.of(commonsPhoto(sha1 = null))!!

        assertThat(copy.revisionOf(credit(sha1 = "any"))).isEqualTo(CommonsCopy.Revision.Current)
        assertThat(copy.revisionOf(credit(sha1 = "any", author = "Someone Else")))
            .isEqualTo(CommonsCopy.Revision.Unlike)
        assertThat(copy.revisionOf(credit(sha1 = "any", license = "CC BY 4.0")))
            .isEqualTo(CommonsCopy.Revision.Unlike)
    }

    private fun commonsPhoto(
        sourceUrl: String = "https://commons.wikimedia.org/wiki/File:Falls.jpg",
        sha1: String? = "abc123"
    ) = HikePhoto(
        id = "copy",
        hikeId = hikeId,
        capturedAtEpochMillis = 1L,
        importedAuthorName = "Clara Berg",
        license = HikePhotoLicense(name = "CC BY-SA 4.0", sourceUrl = sourceUrl, fileSha1 = sha1)
    )

    private fun credit(sha1: String?, author: String = "Clara Berg", license: String = "CC BY-SA 4.0") =
        CommonsPhotoCredit(
            author = author,
            license = CommonsPhotoLicense(
                name = license,
                sourceUrl = "https://commons.wikimedia.org/wiki/File:Falls.jpg",
                fileSha1 = sha1
            )
        )
}
