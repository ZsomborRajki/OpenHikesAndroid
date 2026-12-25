package app.openhikes.core.ui.photo

import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikePhotoLicense
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PhotoCaptionTest {
    private val sourceUrl = "https://commons.wikimedia.org/wiki/File:Gorge.jpg"
    private val bySa = HikePhotoLicense(
        name = "CC BY-SA 4.0",
        url = "https://creativecommons.org/licenses/by-sa/4.0/",
        sourceUrl = sourceUrl
    )
    private val publicDomain = HikePhotoLicense(name = "Public domain", url = null, sourceUrl = sourceUrl)

    @Test
    fun aCommonsPhotoLinksItsSourceAndItsLicenseAndNamesItsAuthor() {
        val caption = PhotoCaption.commons(author = " Clara Berg ", license = bySa, words = EnglishWords)

        assertThat(caption).isEqualTo(
            PhotoCaption(
                headline = "From Wikimedia Commons",
                sourceLink = PhotoCaptionLink(words = "Wikimedia Commons", url = sourceUrl),
                detail = "Photo by Clara Berg",
                licenseLink = PhotoCaptionLink(words = "CC BY-SA 4.0", url = bySa.url!!)
            )
        )
    }

    @Test
    fun anAbsentOrUnsafePageLeavesTheCreditAsText() {
        for (page in listOf("", "tel:123")) {
            val credit = bySa.copy(sourceUrl = page, url = "intent://example.org")
            val caption = PhotoCaption.commons("Clara Berg", credit, EnglishWords)

            assertThat(caption.sourceLink).isNull()
            assertThat(caption.licenseLink).isNull()
            assertThat(caption.headline).isEqualTo("Photo by Clara Berg · CC BY-SA 4.0")
            assertThat(caption.spokenCredit).isEqualTo(caption.headline)
        }
    }

    @Test
    fun aLicenseWithNoPageIsNamedInTheDetailInstead() {
        assertThat(PhotoCaption.commons(author = "Clara Berg", license = publicDomain, words = EnglishWords).detail)
            .isEqualTo("Photo by Clara Berg · Public domain")
        val unnamed = PhotoCaption.commons(author = "  ", license = publicDomain, words = EnglishWords)
        assertThat(unnamed.detail).isEqualTo("Photo · Public domain")
        assertThat(unnamed.licenseLink).isNull()
        assertThat(PhotoCaption.commons(author = null, license = bySa, words = EnglishWords).detail).isNull()
    }

    @Test
    fun theSourceLinkRunsToTheEndOfAnInflectedWord() {
        assertThat(PhotoCaption.word("Wikimedia Commons", "S Wikimedia Commonsa")).isEqualTo("Wikimedia Commonsa")
        assertThat(PhotoCaption.word("Wikimedia Commons", "Wikimedia Commons’tan")).isEqualTo("Wikimedia Commons’tan")
        assertThat(PhotoCaption.word("Wikimedia Commons", "Source : Wikimedia Commons"))
            .isEqualTo("Wikimedia Commons")
        assertThat(PhotoCaption.word("Wikimedia Commons", "Commons")).isEqualTo("Commons")
    }

    @Test
    fun aHikePhotoIsCreditedToWhoeverTookItOrGoesByWhenItWasTaken() {
        val own = HikePhoto(id = "own", hikeId = HikeId("hike"), capturedAtEpochMillis = 42L)
        val imported = own.copy(id = "imported", importedFromListingId = "listing", importedAuthorName = "Lukas Weber")
        val commons = imported.copy(id = "commons", license = bySa)
        val takenAt: (Long) -> String = { millis -> "taken at $millis" }

        assertThat(PhotoCaption.hikePhoto(own, "Untersberg", EnglishWords, takenAt))
            .isEqualTo(PhotoCaption(headline = "taken at 42", detail = "Untersberg"))
        assertThat(PhotoCaption.hikePhoto(imported, "Untersberg", EnglishWords, takenAt))
            .isEqualTo(PhotoCaption(headline = "Photo by Lukas Weber", detail = "Untersberg"))
        assertThat(PhotoCaption.hikePhoto(own, " ", EnglishWords, takenAt).detail).isNull()
        assertThat(PhotoCaption.hikePhoto(commons, "Untersberg", EnglishWords, takenAt))
            .isEqualTo(PhotoCaption.commons("Lukas Weber", bySa, EnglishWords))
    }

    private object EnglishWords : PhotoCaptionWords {
        override fun fromCommons(): String = "From Wikimedia Commons"

        override fun commonsName(): String = "Wikimedia Commons"

        override fun photoBy(author: String): String = "Photo by $author"

        override fun photoByWithLicense(author: String, license: String): String = "Photo by $author · $license"

        override fun photoWithLicense(license: String): String = "Photo · $license"
    }
}
