package app.openhikes.core.model

import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * A report about a published hike, or about photos another hiker added to a trail, as the mail
 * the hiker sends to the person who reviews what is published. Reporting needs no account: the
 * app opens the hiker's own mail app with this filled in, and nothing is sent until they send it.
 *
 * The subject names the record and the body lists every record a reviewer would delete, in the
 * words the iOS app's reports use, so a reviewer reads a report from either app the same way.
 * Like the iOS app's, the body is English whatever the phone's language: it is read by the
 * reviewer, not by the hiker. Reporting a photo names the photos' own records and the hike they
 * hang on, and says the hike is not part of the report.
 */
data class CommunityReport(val recipient: String, val listing: CommunityListing, val photo: SharedPhotoAuthor? = null) {
    val subject: String
        get() = photo?.contributionId?.let { "OpenHikes photo report: $it" } ?: "OpenHikes report: ${listing.id}"

    val body: String
        get() = buildList {
            val contributionId = photo?.contributionId
            add(
                if (contributionId == null) {
                    "A hike published in OpenHikes has been reported."
                } else {
                    "A photo somebody added to a hike in OpenHikes has been reported."
                }
            )
            add("")
            add("What’s wrong (write it here):")
            add("")
            if (photo != null && contributionId != null) {
                addAll(
                    listOf(
                        "",
                        "The photos",
                        "Added by: ${photo.name.ifBlank { NO_NAME }}",
                        "",
                        "Records to review",
                        "$CONTRIBUTION_TYPE: $contributionId",
                        "",
                        "Deleting the $CONTRIBUTION_TYPE record takes the photos off the hike.",
                        "The hike below is somebody else’s and is not part of this report."
                    )
                )
            }
            val publication = listing.publication
            addAll(
                listOf(
                    "",
                    if (contributionId == null) "The hike" else "The hike they were added to",
                    "Title: ${listing.title}"
                )
            )
            if (publication != null) {
                add("Shared by: ${publication.authorName.ifBlank { NO_NAME }}")
                add("Hiked: ${publication.hikeDateEpochMillis?.let(::reviewerDate) ?: "(not recorded)"}")
                publication.publishedAtEpochMillis?.let { add("Published: ${reviewerDate(it)}") }
            }
            if (contributionId == null && publication != null) {
                addAll(
                    listOf(
                        "",
                        "Records to review",
                        "$LISTING_TYPE: ${listing.id}",
                        "$SUBMISSION_TYPE: ${publication.submissionId}",
                        "",
                        "Deleting the $LISTING_TYPE record unlists the hike; deleting the",
                        "$SUBMISSION_TYPE record removes the route and photographs behind it."
                    )
                )
            } else if (contributionId != null && listing.isCurated) {
                add("From OpenStreetMap: ${listing.osmRelationUrl ?: listing.id}")
            }
            add("")
            add("Sent from OpenHikes for Android.")
        }.joinToString(separator = "\n")

    /** The `mailto:` address that opens this report in a mail app, its subject and body percent-encoded. */
    val mailtoUri: String
        get() = "mailto:$recipient?subject=${encode(subject)}&body=${encode(body)}"

    /** The whole report as text, for a hiker whose phone has no mail app to send it themselves. */
    val plainText: String
        get() = "To: $recipient\nSubject: $subject\n\n$body"

    companion object {
        const val LISTING_TYPE = "CommunityHike"
        const val SUBMISSION_TYPE = "CommunityHikeSubmission"
        const val CONTRIBUTION_TYPE = "CommunityPhotoContribution"
        private const val NO_NAME = "(no name given)"
        private val REVIEWER_DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC)

        private fun reviewerDate(epochMillis: Long): String = REVIEWER_DATE.format(Instant.ofEpochMilli(epochMillis))

        // URLEncoder writes a space as "+", which a mailto body keeps as a plus sign.
        private fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20")
    }
}
