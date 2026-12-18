package app.openhikes.core.network

import app.openhikes.core.common.BoundedText
import app.openhikes.core.common.TextBound
import app.openhikes.core.model.CommunityIdentity
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.CommunityOrigin
import app.openhikes.core.model.CommunityPublication
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Mercator
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/**
 * The record types and fields the iOS app's `CommunitySchema` names, read here exactly as it
 * spells them. Only [LISTING] is ever queried for a list: it is the type only a reviewer can
 * create, so a record of it is a hike a person reviewed and published. The rest are fetched by
 * the names a listing or a contribution gives, never searched.
 */
internal object CommunitySchema {
    const val LISTING = "CommunityHike"
    const val SUBMISSION = "CommunityHikeSubmission"
    const val CONTRIBUTION = "CommunityPhotoContribution"
    const val PHOTO_SUBMISSION = "CommunityPhotoSubmission"

    object Listing {
        const val SUBMISSION = "submission"
        const val TITLE = "title"
        const val AUTHOR_NAME = "authorName"
        const val HIKE_DATE = "hikeDate"
        const val DISTANCE_METERS = "distanceMeters"
        const val PHOTO_COUNT = "photoCount"
        const val LOCATION = "location"
        const val PUBLISHED_AT = "publishedAt"
        const val AUTHOR_ID = "authorID"
        val ALL = listOf(
            SUBMISSION,
            TITLE,
            AUTHOR_NAME,
            HIKE_DATE,
            DISTANCE_METERS,
            PHOTO_COUNT,
            LOCATION,
            PUBLISHED_AT,
            AUTHOR_ID
        )
    }

    object Submission {
        const val TRACK_DESCRIPTION = "trackDescription"
        const val ROUTE = "route"
        const val ROUTE_OUTLINE = "routeOutline"
        const val PHOTOS = "photos"
        const val PHOTO_PINS = "photoPins"
        val DETAIL = listOf(TRACK_DESCRIPTION, ROUTE, PHOTOS, PHOTO_PINS)
    }

    object Contribution {
        const val LISTING = "listing"
        const val PHOTO_SUBMISSION = "photoSubmission"
        const val AUTHOR_NAME = "authorName"
        const val AUTHOR_ID = "authorID"
        const val PHOTO_COUNT = "photoCount"
        const val PUBLISHED_AT = "publishedAt"
        val ALL = listOf(LISTING, PHOTO_SUBMISSION, AUTHOR_NAME, AUTHOR_ID, PHOTO_COUNT, PUBLISHED_AT)
    }

    object PhotoSubmission {
        const val PHOTOS = "photos"
        const val PHOTO_PINS = "photoPins"
        val DETAIL = listOf(PHOTOS, PHOTO_PINS)
    }
}

/** One asset field of a record: where to download it, for about an hour, and how big it says it is. */
internal data class CloudKitAsset(val downloadUrl: String, val size: Long?)

/**
 * One record as CloudKit Web Services returns it (a "record dictionary"), with typed readers for
 * its fields. Each reader answers `null` for a field that is absent, or whose value is not the
 * type asked for, as the iOS app's `record[field] as? Type` does.
 */
internal class CloudKitRecord(
    val recordName: String,
    val recordType: String,
    private val fields: JsonObject,
    val createdEpochMillis: Long?
) {
    fun string(name: String): String? = value(name, "STRING")
        ?.let { it as? JsonPrimitive }
        ?.takeIf { it.isString }
        ?.content

    fun double(name: String): Double? = value(name, "DOUBLE")?.let { it as? JsonPrimitive }
        ?.takeIf { !it.isString }
        ?.doubleOrNull
        ?.takeIf { it.isFinite() }

    fun long(name: String): Long? = value(name, "INT64")?.let { it as? JsonPrimitive }
        ?.takeIf { !it.isString }
        ?.longOrNull

    fun timestamp(name: String): Long? = value(name, "TIMESTAMP")?.let { it as? JsonPrimitive }
        ?.takeIf { !it.isString }
        ?.longOrNull

    fun reference(name: String): String? = (value(name, "REFERENCE") as? JsonObject)
        ?.stringAt("recordName")
        ?.takeIf { it.isNotEmpty() }

    fun location(name: String): GeoCoordinate? {
        val location = value(name, "LOCATION") as? JsonObject ?: return null
        val latitude = (location["latitude"] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
        val longitude = (location["longitude"] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
        return if (latitude != null && longitude != null && Mercator.isRepresentable(latitude, longitude)) {
            GeoCoordinate(latitude, longitude)
        } else {
            null
        }
    }

    fun asset(name: String): CloudKitAsset? = (value(name, "ASSETID") as? JsonObject)?.toAsset()

    /** The assets of an asset-list field, one entry per asset in order: `null` where one has no download. */
    fun assets(name: String): List<CloudKitAsset?> =
        (value(name, "ASSETID_LIST") as? JsonArray)?.map { (it as? JsonObject)?.toAsset() }.orEmpty()

    /** The field's value, when it is there and its declared type, if it declares one, is [type]. */
    private fun value(name: String, type: String): JsonElement? {
        val field = fields[name] as? JsonObject ?: return null
        val declared = (field["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return if (declared == null || declared == type) field["value"] else null
    }

    private fun JsonObject.toAsset(): CloudKitAsset? {
        val url = stringAt("downloadURL")?.takeIf { it.isNotEmpty() } ?: return null
        val size = (this["size"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
        return CloudKitAsset(downloadUrl = url, size = size)
    }

    companion object {
        /** The record in [element], or `null` when it is an error dictionary or not a record at all. */
        fun from(element: JsonElement): CloudKitRecord? {
            val record = (element as? JsonObject)?.takeIf { it.stringAt("serverErrorCode") == null }
            val recordName = record?.stringAt("recordName")?.takeIf { it.isNotEmpty() }
            val recordType = record?.stringAt("recordType")
            if (record == null || recordName == null || recordType == null) return null
            val fields = record["fields"] as? JsonObject ?: JsonObject(emptyMap())
            val created = (record["created"] as? JsonObject)?.get("timestamp")
                ?.let { it as? JsonPrimitive }?.takeIf { !it.isString }?.longOrNull
            return CloudKitRecord(recordName, recordType, fields, created)
        }
    }
}

internal fun JsonObject.stringAt(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

/**
 * Which published records the app shows, and how it reads them: the iOS app's
 * `CommunityListing(record:)` and `ContributionRecord(record:)`, rule for rule.
 *
 * A listing is shown only when it is a [CommunitySchema.LISTING] record (a type only a reviewer
 * can create, so every one of them is a hike a person reviewed and published) that names its
 * submission, has a title and a location, and names the account that sent it ([CommunityPublication.authorId],
 * trimmed and not empty: a listing nobody could block is not shown). A record whose name looks
 * like a curated route's id is refused too, so a published hike can never pass for an
 * OpenStreetMap one. Text is bounded on the way in: titles as hike titles, names as credits.
 * A contribution is shown only when it names its photos' record and the account that sent them.
 */
internal object PublishedRecordReader {
    fun listing(record: CloudKitRecord): CommunityListing? {
        val submissionId = record.reference(CommunitySchema.Listing.SUBMISSION)
        val title = record.string(CommunitySchema.Listing.TITLE)
        val location = record.location(CommunitySchema.Listing.LOCATION)
        val authorId = record.string(CommunitySchema.Listing.AUTHOR_ID)?.trim()?.takeIf { it.isNotEmpty() }
        val isShown = record.recordType == CommunitySchema.LISTING &&
            submissionId != null &&
            title != null &&
            location != null &&
            authorId != null &&
            !CommunityIdentity.isCurated(record.recordName)
        if (!isShown) return null
        return CommunityListing(
            id = record.recordName,
            origin = CommunityOrigin.COMMUNITY,
            title = BoundedText.boundedOrEmpty(title, TextBound.TITLE),
            distanceMeters = record.double(CommunitySchema.Listing.DISTANCE_METERS)?.takeIf { it >= 0.0 } ?: 0.0,
            trailhead = location,
            publication = CommunityPublication(
                submissionId = submissionId,
                authorId = authorId,
                authorName = BoundedText.boundedOrEmpty(
                    record.string(CommunitySchema.Listing.AUTHOR_NAME),
                    TextBound.CREDIT
                ),
                hikeDateEpochMillis = record.timestamp(CommunitySchema.Listing.HIKE_DATE),
                photoCount = record.long(CommunitySchema.Listing.PHOTO_COUNT)
                    ?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt() ?: 0,
                publishedAtEpochMillis = record.timestamp(CommunitySchema.Listing.PUBLISHED_AT)
                    ?: record.createdEpochMillis
            )
        )
    }

    fun contribution(record: CloudKitRecord): PublishedContribution? {
        val photoSubmissionId = record.reference(CommunitySchema.Contribution.PHOTO_SUBMISSION)
        val authorId = record.string(CommunitySchema.Contribution.AUTHOR_ID)?.trim()?.takeIf { it.isNotEmpty() }
        if (record.recordType != CommunitySchema.CONTRIBUTION || photoSubmissionId == null || authorId == null) {
            return null
        }
        return PublishedContribution(
            id = record.recordName,
            photoSubmissionId = photoSubmissionId,
            authorId = authorId,
            authorName = BoundedText.boundedOrEmpty(
                record.string(CommunitySchema.Contribution.AUTHOR_NAME),
                TextBound.CREDIT
            ),
            publishedAtEpochMillis = record.timestamp(CommunitySchema.Contribution.PUBLISHED_AT)
                ?: record.createdEpochMillis,
            photoCount = record.long(CommunitySchema.Contribution.PHOTO_COUNT)
                ?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt() ?: 0
        )
    }

    /**
     * The sets of photos to fetch, in published order, stopping before the set that would take
     * the trail past [maximumPhotos]; the first set is always taken.
     */
    fun withinPhotoBudget(contributions: List<PublishedContribution>, maximumPhotos: Int): List<PublishedContribution> {
        val kept = ArrayList<PublishedContribution>(contributions.size)
        var total = 0
        for (contribution in contributions) {
            if (kept.isNotEmpty() && total + contribution.photoCount > maximumPhotos) break
            total += contribution.photoCount
            kept += contribution
        }
        return kept
    }
}

/** A set of photos a reviewer added to a trail, as its record describes it. */
internal data class PublishedContribution(
    val id: String,
    val photoSubmissionId: String,
    val authorId: String,
    val authorName: String,
    val publishedAtEpochMillis: Long?,
    val photoCount: Int
)
