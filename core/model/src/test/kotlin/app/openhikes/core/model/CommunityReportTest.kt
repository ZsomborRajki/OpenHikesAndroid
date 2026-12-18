package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import org.junit.Test

class CommunityReportTest {
    private val listing = CommunityListing(
        id = "listing-1",
        origin = CommunityOrigin.COMMUNITY,
        title = "Sunrise & Ridge",
        distanceMeters = 5_000.0,
        trailhead = GeoCoordinate(47.6, 13.0),
        publication = CommunityPublication(
            submissionId = "submission-1",
            authorId = "_author",
            authorName = "Anna",
            hikeDateEpochMillis = 1_719_792_000_000L,
            publishedAtEpochMillis = 1_720_396_800_000L
        )
    )

    @Test
    fun aHikeReportNamesTheListingAndItsSubmissionForTheReviewer() {
        val report = CommunityReport(recipient = RECIPIENT, listing = listing)

        assertThat(report.subject).isEqualTo("OpenHikes report: listing-1")
        assertThat(report.body).contains("Title: Sunrise & Ridge")
        assertThat(report.body).contains("Shared by: Anna")
        assertThat(report.body).contains("Hiked: 2024-07-01")
        assertThat(report.body).contains("CommunityHike: listing-1")
        assertThat(report.body).contains("CommunityHikeSubmission: submission-1")
        assertThat(report.body).doesNotContain("CommunityPhotoContribution")
    }

    @Test
    fun aPhotoReportNamesTheContributionAndSaysTheHikeIsNotPartOfIt() {
        val photo = SharedPhotoAuthor(
            authorId = "_mia",
            name = "",
            listingId = listing.id,
            contributionId = "contribution-7"
        )
        val report = CommunityReport(recipient = RECIPIENT, listing = listing, photo = photo)

        assertThat(report.subject).isEqualTo("OpenHikes photo report: contribution-7")
        assertThat(report.body).contains("Added by: (no name given)")
        assertThat(report.body).contains("CommunityPhotoContribution: contribution-7")
        assertThat(report.body).contains("is not part of this report")
        assertThat(report.body).doesNotContain("CommunityHikeSubmission: submission-1")
    }

    @Test
    fun theMailtoAddressCarriesSubjectAndBodyPercentEncoded() {
        val report = CommunityReport(recipient = RECIPIENT, listing = listing)

        val uri = URI(report.mailtoUri)
        assertThat(uri.scheme).isEqualTo("mailto")
        assertThat(report.mailtoUri).startsWith("mailto:$RECIPIENT?subject=")
        assertThat(report.mailtoUri).doesNotContain("+")
        assertThat(report.mailtoUri).doesNotContain(" ")
        val query = report.mailtoUri.substringAfter('?').split('&').associate {
            it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), StandardCharsets.UTF_8)
        }
        assertThat(query["subject"]).isEqualTo(report.subject)
        assertThat(query["body"]).isEqualTo(report.body)
    }

    @Test
    fun thePlainTextNamesWhereToSendIt() {
        val report = CommunityReport(recipient = RECIPIENT, listing = listing)

        assertThat(report.plainText).startsWith("To: $RECIPIENT\nSubject: OpenHikes report: listing-1\n\n")
    }

    private companion object {
        const val RECIPIENT = "reports@example.org"
    }
}
