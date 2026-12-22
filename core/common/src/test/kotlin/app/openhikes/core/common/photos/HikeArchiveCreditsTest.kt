package app.openhikes.core.common.photos

import app.openhikes.core.common.TextBound
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikePhotoLicense
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HikeArchiveCreditsTest {
    @Test
    fun dataFileRoundTripsEveryPartOfTheCredit() {
        val data = HikeArchiveCredits.encodeData(
            listOf(
                commons("a", author = "Bavarian Hiker", sha1 = "0123456789ABCDEF0123456789abcdef01234567") to
                    "Photos/photo-1.jpeg",
                commons("b", author = null) to "Photos/photo-2.jpeg",
                own("c") to "Photos/photo-3.jpeg"
            )
        )

        val credits = HikeArchiveCredits.read(data = data, text = null, maxEntries = 10)

        assertThat(credits.keys).containsExactly("Photos/photo-1.jpeg", "Photos/photo-2.jpeg")
        assertThat(credits["Photos/photo-1.jpeg"]).isEqualTo(
            ArchivedPhotoCredit.Credited(
                author = "Bavarian Hiker",
                license = LICENSE.copy(fileSha1 = "0123456789abcdef0123456789abcdef01234567")
            )
        )
        assertThat(credits["Photos/photo-2.jpeg"]).isEqualTo(ArchivedPhotoCredit.Credited(null, LICENSE))
    }

    @Test
    fun noCreditedPhotoWritesNoDataFile() {
        assertThat(HikeArchiveCredits.encodeData(listOf(own("c") to "Photos/photo-1.jpeg"))).isEmpty()
    }

    @Test
    fun androidTextLinesReadBackWhenThereIsNoDataFile() {
        val text = listOfNotNull(
            HikeArchiveCredits.textLine("Photos/photo-1.jpeg", commons("a", author = "A · B")),
            HikeArchiveCredits.textLine("Photos/photo-2.jpeg", commons("b", author = null)),
            HikeArchiveCredits.textLine(
                "Photos/photo-3.jpeg",
                commons("c", author = "Hiker", license = LICENSE.copy(name = "Public domain", url = null))
            )
        ).joinToString("\n", postfix = "\n")

        val credits = HikeArchiveCredits.read(data = null, text = text.toByteArray(), maxEntries = 10)

        assertThat(credits["Photos/photo-1.jpeg"]).isEqualTo(ArchivedPhotoCredit.Credited("A · B", LICENSE))
        assertThat(credits["Photos/photo-2.jpeg"]).isEqualTo(ArchivedPhotoCredit.Credited(null, LICENSE))
        assertThat(credits["Photos/photo-3.jpeg"]).isEqualTo(
            ArchivedPhotoCredit.Credited("Hiker", LICENSE.copy(name = "Public domain", url = null))
        )
    }

    @Test
    fun iosBlocksReadBackInAnyLanguageIosWrites() {
        val text = """
            Photos/photo-1.jpeg
            Photo by Bavarian Hiker · CC BY-SA 4.0
            https://commons.wikimedia.org/wiki/File:Thumsee.jpg
            https://creativecommons.org/licenses/by-sa/4.0/

            Photos/photo-2.heic
            Foto von Wanderin · CC BY-SA 4.0
            https://commons.wikimedia.org/wiki/File:Thumsee.jpg

            Photos/photo-3.jpeg
            Fotó · CC BY-SA 4.0
            https://commons.wikimedia.org/wiki/File:Thumsee.jpg

            Photos/photo-4.jpeg
            写真: Aki · CC BY-SA 4.0
            https://commons.wikimedia.org/wiki/File:Thumsee.jpg
            https://creativecommons.org/licenses/by-sa/4.0/

            Photos/photo-5.jpeg
            写真 · CC BY-SA 4.0
            https://commons.wikimedia.org/wiki/File:Thumsee.jpg

            Photos/photo-6.jpeg
            写真の説明: 誰か · CC BY-SA 4.0
            https://commons.wikimedia.org/wiki/File:Thumsee.jpg
        """.trimIndent()

        val credits = HikeArchiveCredits.read(data = null, text = text.toByteArray(), maxEntries = 10)

        assertThat(credits["Photos/photo-1.jpeg"]).isEqualTo(ArchivedPhotoCredit.Credited("Bavarian Hiker", LICENSE))
        assertThat(credits["Photos/photo-2.heic"])
            .isEqualTo(ArchivedPhotoCredit.Credited("Wanderin", LICENSE.copy(url = null)))
        assertThat(credits["Photos/photo-3.jpeg"])
            .isEqualTo(ArchivedPhotoCredit.Credited(null, LICENSE.copy(url = null)))
        assertThat(credits["Photos/photo-4.jpeg"]).isEqualTo(ArchivedPhotoCredit.Credited("Aki", LICENSE))
        assertThat(credits["Photos/photo-5.jpeg"])
            .isEqualTo(ArchivedPhotoCredit.Credited(null, LICENSE.copy(url = null)))
        assertThat(credits["Photos/photo-6.jpeg"])
            .isEqualTo(ArchivedPhotoCredit.Credited(null, LICENSE.copy(url = null)))
    }

    @Test
    fun dataFileWinsOverTextAndAnUnreadableOneFallsBackToIt() {
        val data = HikeArchiveCredits.encodeData(listOf(commons("a", author = "From data") to "Photos/photo-1.jpeg"))
        val text = HikeArchiveCredits.textLine("Photos/photo-1.jpeg", commons("a", author = "From text"))!!
            .toByteArray()

        assertThat(HikeArchiveCredits.read(data, text, maxEntries = 10)["Photos/photo-1.jpeg"])
            .isEqualTo(ArchivedPhotoCredit.Credited("From data", LICENSE))
        assertThat(HikeArchiveCredits.read("{not json".toByteArray(), text, maxEntries = 10)["Photos/photo-1.jpeg"])
            .isEqualTo(ArchivedPhotoCredit.Credited("From text", LICENSE))
        assertThat(HikeArchiveCredits.read("""{"version":2,"photos":[]}""".toByteArray(), text, 10).keys)
            .containsExactly("Photos/photo-1.jpeg")
    }

    @Test
    fun untrustedOrIncompleteCreditsAreUnusableNotGuessed() {
        assertThat(credit(source = "https://example.org/wiki/File:Thumsee.jpg")).isEqualTo(ArchivedPhotoCredit.Unusable)
        assertThat(credit(source = "http://commons.wikimedia.org/wiki/File:Thumsee.jpg"))
            .isEqualTo(ArchivedPhotoCredit.Unusable)
        assertThat(credit(source = "https://commons.wikimedia.org/wiki/Category:Alps"))
            .isEqualTo(ArchivedPhotoCredit.Unusable)
        assertThat(credit(source = "https://user@commons.wikimedia.org/wiki/File:Thumsee.jpg"))
            .isEqualTo(ArchivedPhotoCredit.Unusable)
        assertThat(credit(source = null)).isEqualTo(ArchivedPhotoCredit.Unusable)
        assertThat(credit(name = "CC BY-NC 4.0")).isEqualTo(ArchivedPhotoCredit.Unusable)
        assertThat(credit(name = "All rights reserved")).isEqualTo(ArchivedPhotoCredit.Unusable)
        assertThat(credit(name = null)).isEqualTo(ArchivedPhotoCredit.Unusable)
    }

    @Test
    fun licenseLinkOffCreativeCommonsIsDroppedButTheCreditKept() {
        val credited = credit(url = "https://evil.example/licenses/by-sa/4.0/") as ArchivedPhotoCredit.Credited
        assertThat(credited.license.url).isNull()
        assertThat(credited.license.sourceUrl).isEqualTo(LICENSE.sourceUrl)
        assertThat((credit(url = "javascript:alert(1)") as ArchivedPhotoCredit.Credited).license.url).isNull()
    }

    @Test
    fun linksThatOnlyLookLikeCommonsOrCreativeCommonsAreNotTrusted() {
        assertThat(credit(source = "https://commons.wikimedia.org.evil.example/wiki/File:Thumsee.jpg"))
            .isEqualTo(ArchivedPhotoCredit.Unusable)
        assertThat(credit(source = "https://commons.wikimedia.org:8443/wiki/File:Thumsee.jpg"))
            .isEqualTo(ArchivedPhotoCredit.Unusable)
        val lookalike = credit(url = "https://creativecommons.org.evil.example/licenses/by-sa/4.0/")
        assertThat((lookalike as ArchivedPhotoCredit.Credited).license.url).isNull()
        val withUser = credit(url = "https://creativecommons.org@evil.example/licenses/by-sa/4.0/")
        assertThat((withUser as ArchivedPhotoCredit.Credited).license.url).isNull()
    }

    @Test
    fun controlAndBidirectionalCharactersInACreditCannotReshapeIt() {
        val data = HikeArchiveCredits.encodeData(
            listOf(
                commons("a", author = "Eve\u202E0.4 AS-YB CC\nPhotos/photo-2.jpeg — Photo by Mallory") to
                    "Photos/photo-1.jpeg"
            )
        )

        val credited = HikeArchiveCredits.read(data, null, maxEntries = 10)["Photos/photo-1.jpeg"]
            as ArchivedPhotoCredit.Credited

        assertThat(credited.author).doesNotContainMatch("[\\u202A-\\u202E\\u2066-\\u2069\\p{Cntrl}]")
        assertThat(credited.author).startsWith("Eve0.4 AS-YB CC Photos/")
        assertThat(HikeArchiveCredits.textLine("Photos/photo-1.jpeg", commons("a", credited.author)))
            .doesNotContain("\n")
    }

    @Test
    fun aVeryLongAuthorIsBounded() {
        val data = HikeArchiveCredits.encodeData(listOf(commons("a", author = "A".repeat(10_000)) to "Photos/p.jpeg"))

        val credited = HikeArchiveCredits.read(data, null, maxEntries = 10)["Photos/p.jpeg"]
            as ArchivedPhotoCredit.Credited

        assertThat(credited.author!!.length).isAtMost(TextBound.CREDIT.characters)
    }

    @Test
    fun aFileCreditedTwiceIsUnusableAndPathsOutsideTheArchiveAreIgnored() {
        val line = HikeArchiveCredits.textLine("Photos/photo-1.jpeg", commons("a", author = "A"))!!
        val other = HikeArchiveCredits.textLine("Photos/photo-1.jpeg", commons("b", author = "B"))!!
        val escape = HikeArchiveCredits.textLine("../Photos/photo-2.jpeg", commons("c", author = "C"))!!

        val credits = HikeArchiveCredits.read(null, "$line\n$other\n$escape\n".toByteArray(), maxEntries = 10)

        assertThat(credits).containsExactly("Photos/photo-1.jpeg", ArchivedPhotoCredit.Unusable)
    }

    @Test
    fun malformedTextLinesAreUnusableForTheirFileOnly() {
        val good = HikeArchiveCredits.textLine("Photos/photo-1.jpeg", commons("a", author = "A"))!!
        val text = "$good\nPhotos/photo-2.jpeg — Photo by somebody\nPhotos/photo-3.jpeg\njust one line\n"

        val credits = HikeArchiveCredits.read(null, text.toByteArray(), maxEntries = 10)

        assertThat(credits["Photos/photo-1.jpeg"]).isEqualTo(ArchivedPhotoCredit.Credited("A", LICENSE))
        assertThat(credits["Photos/photo-2.jpeg"]).isEqualTo(ArchivedPhotoCredit.Unusable)
        assertThat(credits["Photos/photo-3.jpeg"]).isEqualTo(ArchivedPhotoCredit.Unusable)
    }

    @Test
    fun moreCreditsThanAnArchiveHoldsAndOversizedFilesAreNotTrusted() {
        val lines = (1..3).joinToString("\n") { index ->
            HikeArchiveCredits.textLine("Photos/photo-$index.jpeg", commons("$index", author = "A"))!!
        }
        assertThat(HikeArchiveCredits.read(null, lines.toByteArray(), maxEntries = 2)).isEmpty()
        val oversized = ByteArray(HikeArchiveCredits.MAX_FILE_BYTES + 1) { ' '.code.toByte() }
        assertThat(HikeArchiveCredits.read(oversized, null, maxEntries = 2)).isEmpty()
    }

    private fun credit(
        name: String? = LICENSE.name,
        url: String? = LICENSE.url,
        source: String? = LICENSE.sourceUrl
    ): ArchivedPhotoCredit = HikeArchiveCredits.credit(
        author = "A",
        licenseName = name,
        licenseUrl = url,
        sourceUrl = source
    )

    private fun commons(id: String, author: String?, sha1: String? = null, license: HikePhotoLicense = LICENSE) =
        HikePhoto(
            id = id,
            hikeId = HikeId("hike"),
            capturedAtEpochMillis = 0L,
            importedAuthorName = author,
            license = license.copy(fileSha1 = sha1)
        )

    private fun own(id: String) = HikePhoto(id = id, hikeId = HikeId("hike"), capturedAtEpochMillis = 0L)

    private companion object {
        val LICENSE = HikePhotoLicense(
            name = "CC BY-SA 4.0",
            url = "https://creativecommons.org/licenses/by-sa/4.0/",
            sourceUrl = "https://commons.wikimedia.org/wiki/File:Thumsee.jpg"
        )
    }
}
