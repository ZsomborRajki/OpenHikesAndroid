package app.openhikes.core.common.photos

import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.CommonsPhotoLicense
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikePhotoLicense
import com.google.common.truth.Truth.assertThat
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Test
import org.xml.sax.InputSource

class PhotoCreditNoticeTest {
    @Test
    fun aCreditNamesTheAuthorAndLicenseThenThePageThenTheLicensesLink() {
        val notice = notice(author = "Clara Berg", licenseUrl = LICENSE_LINK)

        assertThat(notice.text).isEqualTo("Photo by Clara Berg · CC BY-SA 4.0\n$SOURCE_PAGE\n$LICENSE_LINK")
        assertThat(notice.line).isEqualTo("Photo by Clara Berg · CC BY-SA 4.0")
    }

    @Test
    fun aMissingAuthorOrLicenseLinkIsLeftOutRatherThanGuessed() {
        val noAuthor = notice(author = null, licenseUrl = LICENSE_LINK)
        val blankAuthor = notice(author = "  ", licenseUrl = null)
        val noLicenseName = notice(author = "Clara Berg", licenseName = "", licenseUrl = null)

        assertThat(noAuthor.text).isEqualTo("Photo · CC BY-SA 4.0\n$SOURCE_PAGE\n$LICENSE_LINK")
        assertThat(blankAuthor.text).isEqualTo("Photo · CC BY-SA 4.0\n$SOURCE_PAGE")
        assertThat(blankAuthor.text).doesNotContain("nknown")
        assertThat(noLicenseName.text).isEqualTo("Photo by Clara Berg\n$SOURCE_PAGE")
    }

    @Test
    fun aCreditWithNothingUsableHasNoNotice() {
        val nothing = PhotoCreditNotice.of(
            author = null,
            licenseName = " ",
            licenseUrl = "javascript:alert(1)",
            sourceUrl = "",
            wording = EnglishWording
        )

        assertThat(nothing).isNull()
    }

    @Test
    fun aPublicDomainOrCc0PhotoIsCreditedUnderTheNameCommonsGivesAndNoOther() {
        val publicDomain = notice(author = "Anna Huber", licenseUrl = null, licenseName = "Public domain")
        val cc0 = notice(
            author = null,
            licenseUrl = "https://creativecommons.org/publicdomain/zero/1.0/deed.en",
            licenseName = "CC0"
        )

        assertThat(publicDomain.text).isEqualTo("Photo by Anna Huber · Public domain\n$SOURCE_PAGE")
        assertThat(cc0.text).isEqualTo(
            "Photo · CC0\n$SOURCE_PAGE\nhttps://creativecommons.org/publicdomain/zero/1.0/deed.en"
        )
    }

    @Test
    fun aLinkARestoreWouldDropIsNotPassedOnAsTheSourceOrTheLicense() {
        val elsewhere = PhotoCreditNotice.of(
            author = "Clara Berg",
            licenseName = "CC BY-SA 4.0",
            licenseUrl = "https://licenses.example/by-sa",
            sourceUrl = "https://photos.example/wiki/File:Gorge.jpg",
            wording = EnglishWording
        )!!
        val plainHttpPage = PhotoCreditNotice.of(
            author = null,
            licenseName = "CC BY-SA 4.0",
            licenseUrl = "http://creativecommons.org/licenses/by-sa/4.0/",
            sourceUrl = "http://commons.wikimedia.org/wiki/File:Gorge.jpg",
            wording = EnglishWording
        )!!
        val restored = HikeArchiveCredits.credit(
            author = "Clara Berg",
            licenseName = "CC BY-SA 4.0",
            licenseUrl = "https://licenses.example/by-sa",
            sourceUrl = SOURCE_PAGE
        ) as ArchivedPhotoCredit.Credited

        assertThat(elsewhere.text).isEqualTo("Photo by Clara Berg · CC BY-SA 4.0")
        // Commons still names some licenses by an http link; that one stays, as a restore keeps it.
        assertThat(plainHttpPage.text).isEqualTo("Photo · CC BY-SA 4.0\nhttp://creativecommons.org/licenses/by-sa/4.0/")
        assertThat(restored.license.url).isNull()
    }

    @Test
    fun aHikersOwnPhotoHasNoCreditAndNoCommonsText() {
        val own = HikePhoto(id = "own", hikeId = HikeId("hike"), capturedAtEpochMillis = 0L)
        val fromAnotherHiker = own.copy(importedFromListingId = "listing-1", importedAuthorName = "Lukas Weber")

        assertThat(PhotoCreditNotice.of(own, EnglishWording)).isNull()
        assertThat(PhotoCreditNotice.of(fromAnotherHiker, EnglishWording)).isNull()
    }

    @Test
    fun aSavedCopyAndTheCommunityPhotoItCameFromGiveTheSameNotice() {
        val license = HikePhotoLicense(name = "CC BY-SA 4.0", url = LICENSE_LINK, sourceUrl = SOURCE_PAGE)
        val saved = HikePhoto(
            id = "copy",
            hikeId = HikeId("hike"),
            capturedAtEpochMillis = 0L,
            importedAuthorName = "Clara Berg",
            license = license
        )
        val community = CommonsPhotoCredit(
            author = "Clara Berg",
            license = CommonsPhotoLicense(name = "CC BY-SA 4.0", url = LICENSE_LINK, sourceUrl = SOURCE_PAGE)
        )

        assertThat(PhotoCreditNotice.of(saved, EnglishWording))
            .isEqualTo(PhotoCreditNotice.of(community, EnglishWording))
    }

    @Test
    fun anAuthorGivenAsMarkupOrALinkIsReadAsText() {
        val marked = notice(
            author = "<a href=\"//commons.wikimedia.org/wiki/User:Clara\" title=\"User:Clara\">Clara &amp; Jo</a>",
            licenseUrl = null
        )
        val link = notice(author = "https://www.flickr.com/people/clara/", licenseUrl = null)

        assertThat(marked.author).isEqualTo("Clara & Jo")
        assertThat(marked.line).isEqualTo("Photo by Clara & Jo · CC BY-SA 4.0")
        assertThat(link.line).isEqualTo("Photo by https://www.flickr.com/people/clara/ · CC BY-SA 4.0")
    }

    @Test
    fun aLineBreakOrDirectionOverrideInTheAuthorCannotSplitOrReorderTheCredit() {
        val notice = notice(author = "Clara\nBerg‮⁦", licenseUrl = null)

        assertThat(notice.author).isEqualTo("Clara Berg")
        assertThat(notice.text.lines()).hasSize(2)
    }

    @Test
    fun aRightToLeftAuthorIsIsolatedSoTheLicenseStaysInItsPlace() {
        val hebrew = "דנה כהן"
        val notice = notice(author = hebrew, licenseUrl = null)

        assertThat(notice.author).isEqualTo(hebrew)
        assertThat(notice.line).isEqualTo("Photo by ⁨$hebrew⁩ · CC BY-SA 4.0")
        // A left-to-right name needs no isolate.
        assertThat(notice(author = "Zsófia", licenseUrl = null).line).isEqualTo("Photo by Zsófia · CC BY-SA 4.0")
    }

    @Test
    fun aVeryLongAuthorIsCutOnWholeGraphemesAsARestoredArchiveCutsIt() {
        // Eight letters-and-a-mountain make 64 graphemes, the credit bound; a cut by UTF-16 units
        // would split the mountain's surrogate pair or drop its variation selector.
        val unit = "Gipfelx\uD83C\uDFD4\uFE0F"
        val long = unit.repeat(20)

        val notice = notice(author = long, licenseUrl = null)
        val restored = HikeArchiveCredits.credit(
            author = long,
            licenseName = "CC BY-SA 4.0",
            licenseUrl = null,
            sourceUrl = SOURCE_PAGE
        ) as ArchivedPhotoCredit.Credited

        assertThat(notice.author).isEqualTo(unit.repeat(8))
        assertThat(notice.author).isEqualTo(restored.author)
    }

    @Test
    fun aCreditRestoredFromAHikeArchiveSharesTheSameWords() {
        val author = "Clara\tBerg ⁧דנה⁩"
        val restored = HikeArchiveCredits.credit(
            author = author,
            licenseName = "CC BY-SA 4.0",
            licenseUrl = LICENSE_LINK,
            sourceUrl = SOURCE_PAGE
        ) as ArchivedPhotoCredit.Credited
        val restoredPhoto = HikePhoto(
            id = "restored",
            hikeId = HikeId("hike"),
            capturedAtEpochMillis = 0L,
            importedAuthorName = restored.author,
            license = restored.license
        )

        assertThat(PhotoCreditNotice.of(restoredPhoto, EnglishWording)?.text)
            .isEqualTo(notice(author = author, licenseUrl = LICENSE_LINK).text)
    }

    @Test
    fun theAsciiFormKeepsWhatAsciiCanSayAndNeverQuestionMarks() {
        val plain = PhotoCreditNotice.of(
            author = "Clara Berg",
            licenseName = "CC BY-SA 4.0",
            licenseUrl = LICENSE_LINK,
            sourceUrl = "https://commons.wikimedia.org/wiki/File:Zsófia_on_the_ridge.jpg",
            wording = AsciiWording
        )!!
        val accented = notice(author = "Zsófia Kovács", licenseUrl = null)

        assertThat(plain.asciiText).isEqualTo(
            "Credit Clara Berg, CC BY-SA 4.0 " +
                "https://commons.wikimedia.org/wiki/File:Zs%C3%B3fia_on_the_ridge.jpg $LICENSE_LINK"
        )
        assertThat(plain.asciiAuthor).isEqualTo("Clara Berg")
        assertThat(accented.asciiText).isEqualTo("CC BY-SA 4.0 $SOURCE_PAGE")
        assertThat(accented.asciiAuthor).isNull()
    }

    @Test
    fun theXmpPacketHoldsTheWholeNoticeInAsciiCharacterReferences() {
        val notice = notice(author = "Zsófia & Jo \u05D3", licenseUrl = LICENSE_LINK)

        val packet = PhotoCreditXmp.packet(notice)

        assertThat(packet.all { it.code in 0x20..0x7E }).isTrue()
        assertThat(packet).contains("<dc:creator><rdf:Seq><rdf:li>Zs&#xF3;fia &amp; Jo &#x5D3;</rdf:li>")
        assertThat(packet).contains(
            "<rdf:li xml:lang=\"x-default\">Photo by &#x2068;Zs&#xF3;fia &amp; Jo &#x5D3;&#x2069; &#xB7; " +
                "CC BY-SA 4.0&#xA;$SOURCE_PAGE&#xA;$LICENSE_LINK</rdf:li>"
        )
        assertThat(packet).contains("<xmpRights:WebStatement>$LICENSE_LINK</xmpRights:WebStatement>")
    }

    @Test
    fun theXmpPacketStaysWellFormedWhateverTheAuthorHolds() {
        val notice = notice(author = "Clara\uFFFE \uD800Berg & \"Jo\"", licenseUrl = LICENSE_LINK)

        val packet = PhotoCreditXmp.packet(notice)
        val creator = DocumentBuilderFactory.newInstance()
            .apply { isNamespaceAware = true }
            .newDocumentBuilder()
            .parse(InputSource(StringReader(packet)))
            .getElementsByTagNameNS("http://purl.org/dc/elements/1.1/", "creator")
            .item(0)
            .textContent

        assertThat(creator).isEqualTo("Clara\uFFFD \uFFFDBerg & \"Jo\"")
    }

    private fun notice(author: String?, licenseUrl: String?, licenseName: String = "CC BY-SA 4.0"): PhotoCreditNotice =
        PhotoCreditNotice.of(
            author = author,
            licenseName = licenseName,
            licenseUrl = licenseUrl,
            sourceUrl = SOURCE_PAGE,
            wording = EnglishWording
        )!!

    /** The English wording of `values/strings.xml`. */
    private object EnglishWording : PhotoCreditWording {
        override fun byAuthorUnderLicense(author: String, license: String) = "Photo by $author · $license"

        override fun byAuthor(author: String) = "Photo by $author"

        override fun underLicense(license: String) = "Photo · $license"
    }

    private object AsciiWording : PhotoCreditWording {
        override fun byAuthorUnderLicense(author: String, license: String) = "Credit $author, $license"

        override fun byAuthor(author: String) = "Credit $author"

        override fun underLicense(license: String) = "Credit $license"
    }

    private companion object {
        const val SOURCE_PAGE = "https://commons.wikimedia.org/wiki/File:Thumsee_in_autumn.jpg"
        const val LICENSE_LINK = "https://creativecommons.org/licenses/by-sa/4.0/"
    }
}
