package app.openhikes.core.network

import app.openhikes.core.common.BoundedText
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.TextBound
import app.openhikes.core.common.community.PublishedHikeDocuments
import app.openhikes.core.common.community.PublishedPhotoPin
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.CommunityCloudConfig
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.CommunityPageBudget
import app.openhikes.core.model.CommunityPublication
import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.ContributedPhotosAnswer
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.PublishedHikeAnswer
import app.openhikes.core.model.PublishedHikeContents
import app.openhikes.core.model.PublishedHikeOutage
import app.openhikes.core.model.PublishedHikeSource
import app.openhikes.core.model.PublishedListingsAnswer
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.SharedPhotoAuthor
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPurpose
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToLong
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody

/**
 * Reads what other hikers published from the iOS app's CloudKit container, through CloudKit Web
 * Services, with the read-only API token the build carries and nothing else.
 *
 * Every request is a `POST` to the public database of [CommunityCloudConfig.containerId] in its
 * environment, authenticated by `ckAPIToken` alone. No user token is ever sent, nobody is ever
 * signed in, and an answer that asks for a sign-in (`421 AUTHENTICATION_REQUIRED`, which carries
 * a `redirectURL` to Apple's sign-in page) is read as a refusal and its address never opened.
 * Redirects are not followed.
 *
 * What a request carries: the record types and field names below, the searched area's center
 * (rounded to [CENTER_DECIMALS] decimals, about 100 m) and radius for a list, the record names of
 * listings already listed for an outline or a hike, and a trail's id for its added photos. Nothing
 * about the hiker or the device: no account, no identifier, only the app's `User-Agent` and the
 * IP address any request carries. Photos and routes are downloaded from the short-lived addresses
 * CloudKit hands out with a record (`downloadURL`, valid for about an hour), on Apple's own hosts.
 *
 * A list is a `records/query` for [CommunitySchema.LISTING] records within the area's radius of
 * its center, nearest first, as the iOS app's `distanceToLocation:fromLocation:` predicate and
 * `CKLocationSortDescriptor` ask: each page asks for the whole limit, and more pages are asked for
 * under [CommunityPageBudget]. Every record is held to [PublishedRecordReader]. Outlines for the
 * rows come from one `records/lookup` of their submissions.
 *
 * Opening a hike looks up the listing and its submission together, so a hike taken down or
 * unpublished since the list was fetched reads as [PublishedHikeAnswer.Gone]: what is shown is
 * always what is published now. Nothing is asked while [TileNetworkPolicy] holds interactive
 * requests back (offline, Data Saver), or while CloudKit's last `THROTTLED` answer asked to wait.
 */
@Singleton
@Suppress("TooManyFunctions")
class CloudKitPublishedHikeSource @Inject constructor(
    @TileOkHttpClient httpClient: OkHttpClient,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val config: CommunityCloudConfig,
    @CloudKitBaseUrl baseUrl: String,
    private val assetHosts: CloudKitAssetHosts,
    private val clock: OpenHikesClock,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : PublishedHikeSource {
    private val site: HttpUrl = baseUrl.toHttpUrl()
    private val waitUntilEpochMillis = AtomicLong(0L)

    // The tile client's pool and User-Agent, with no redirects and a bound on the whole call.
    private val apiClient: OkHttpClient = httpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    // Asset downloads may be redirected, but only ever to another of Apple's hosts.
    private val assetClient: OkHttpClient = httpClient.newBuilder()
        .followSslRedirects(false)
        .addNetworkInterceptor { chain ->
            if (!assetHosts.allows(chain.request().url)) throw IOException("Refused to download from another host")
            chain.proceed(chain.request())
        }
        .callTimeout(ASSET_CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    override val isConfigured: Boolean
        get() = config.isConfigured

    override suspend fun listings(
        area: CommunitySearchArea,
        limit: Int,
        hiddenAuthorIds: Set<String>
    ): PublishedListingsAnswer = withContext(ioDispatcher) {
        if (limit <= 0 || !area.radiusMeters.isFinite() || area.radiusMeters <= 0.0) {
            return@withContext PublishedListingsAnswer.Listings(emptyList())
        }
        when (
            val collected =
                collect(listingQuery(area, limit), limit, hiddenAuthorIds, PublishedRecordReader::listing) {
                    it.publication?.authorId
                }
        ) {
            is Asked.Answered -> PublishedListingsAnswer.Listings(withOutlines(collected.value))
            is Asked.Refused -> PublishedListingsAnswer.Failed(collected.outage)
        }
    }

    override suspend fun hike(listing: CommunityListing, stagingDirectoryPath: String): PublishedHikeAnswer =
        withContext(ioDispatcher) {
            val submissionId = listing.publication?.submissionId
                ?: return@withContext PublishedHikeAnswer.Gone
            when (
                val looked = lookup(
                    listOf(listing.id, submissionId),
                    CommunitySchema.Listing.ALL + CommunitySchema.Submission.DETAIL
                )
            ) {
                is Asked.Refused -> PublishedHikeAnswer.Failed(looked.outage)
                is Asked.Answered -> openHike(listing, submissionId, looked.value, File(stagingDirectoryPath))
            }
        }

    override suspend fun contributedPhotos(
        listingId: String,
        hiddenAuthorIds: Set<String>,
        stagingDirectoryPath: String
    ): ContributedPhotosAnswer = withContext(ioDispatcher) {
        val collected = collect(
            contributionQuery(listingId),
            MAXIMUM_CONTRIBUTIONS,
            hiddenAuthorIds,
            PublishedRecordReader::contribution
        ) { it.authorId }
        val contributions = when (collected) {
            is Asked.Refused -> return@withContext ContributedPhotosAnswer.Failed(collected.outage)
            is Asked.Answered -> PublishedRecordReader.withinPhotoBudget(collected.value, MAXIMUM_CONTRIBUTED_PHOTOS)
        }
        if (contributions.isEmpty()) return@withContext ContributedPhotosAnswer.Photos(emptyList())
        val looked = lookup(contributions.map { it.photoSubmissionId }, CommunitySchema.PhotoSubmission.DETAIL)
        val submissions = when (looked) {
            is Asked.Refused -> return@withContext ContributedPhotosAnswer.Failed(looked.outage)
            is Asked.Answered -> looked.value
        }
        val photos = contributions.flatMap { contribution ->
            val record = submissions.records[contribution.photoSubmissionId]
                ?.takeIf { it.recordType == CommunitySchema.PHOTO_SUBMISSION }
                ?: return@flatMap emptyList()
            contributedPhotos(listingId, contribution, record, File(stagingDirectoryPath))
        }
        ContributedPhotosAnswer.Photos(photos)
    }

    // region Lists

    private fun listingQuery(area: CommunitySearchArea, limit: Int): JsonObject {
        // A field-value dictionary, as both the filter's fieldValue and the sort's relativeLocation take.
        val center = buildJsonObject {
            putJsonObject("value") {
                put("latitude", rounded(area.center.latitude))
                put("longitude", rounded(area.center.longitude))
            }
            put("type", "LOCATION")
        }
        return buildJsonObject {
            put("resultsLimit", limit)
            putJsonObject("query") {
                put("recordType", CommunitySchema.LISTING)
                putJsonArray("filterBy") {
                    add(
                        buildJsonObject {
                            put("fieldName", CommunitySchema.Listing.LOCATION)
                            put("comparator", "NEAR")
                            put("fieldValue", center)
                            // In meters: the circle's radius around fieldValue.
                            put("distance", area.radiusMeters.roundToLong())
                        }
                    )
                }
                putJsonArray("sortBy") {
                    add(
                        buildJsonObject {
                            put("fieldName", CommunitySchema.Listing.LOCATION)
                            put("ascending", true)
                            put("relativeLocation", center)
                        }
                    )
                }
            }
            putJsonArray("desiredKeys") { CommunitySchema.Listing.ALL.forEach { add(JsonPrimitive(it)) } }
        }
    }

    private fun contributionQuery(listingId: String): JsonObject = buildJsonObject {
        put("resultsLimit", MAXIMUM_CONTRIBUTIONS)
        putJsonObject("query") {
            put("recordType", CommunitySchema.CONTRIBUTION)
            putJsonArray("filterBy") {
                add(
                    buildJsonObject {
                        put("fieldName", CommunitySchema.Contribution.LISTING)
                        put("comparator", "EQUALS")
                        putJsonObject("fieldValue") {
                            put("value", listingId)
                            put("type", "STRING")
                        }
                    }
                )
            }
            putJsonArray("sortBy") {
                add(
                    buildJsonObject {
                        put("fieldName", CommunitySchema.Contribution.PUBLISHED_AT)
                        put("ascending", true)
                    }
                )
            }
        }
        putJsonArray("desiredKeys") { CommunitySchema.Contribution.ALL.forEach { add(JsonPrimitive(it)) } }
    }

    /** Pages of [query] under a [CommunityPageBudget], each record read by [read]. */
    private suspend fun <Row> collect(
        query: JsonObject,
        limit: Int,
        hiddenAuthorIds: Set<String>,
        read: (CloudKitRecord) -> Row?,
        authorId: (Row) -> String?
    ): Asked<List<Row>> {
        val budget = CommunityPageBudget(limit, hiddenAuthorIds, authorId)
        var marker: String? = null
        do {
            currentCoroutineContext().ensureActive()
            val body = marker?.let { JsonObject(query + ("continuationMarker" to JsonPrimitive(it))) } ?: query
            val page = when (val answered = post(QUERY_PATH, body)) {
                is Asked.Refused -> return answered
                is Asked.Answered -> answered.value
            }
            val rows = (page["records"] as? JsonArray).orEmpty().mapNotNull { CloudKitRecord.from(it)?.let(read) }
            marker = page.stringAt("continuationMarker")?.takeIf { it.isNotEmpty() }
        } while (budget.accept(rows, hasMore = marker != null))
        return Asked.Answered(budget.results)
    }

    /**
     * The listings with their outlines, from one lookup of their submissions. An outline that does
     * not come only costs its row its line; the rows are listed either way.
     */
    private suspend fun withOutlines(listings: List<CommunityListing>): List<CommunityListing> {
        val records = listings.mapNotNull { it.publication?.submissionId }.distinct()
            .takeIf { it.isNotEmpty() }
            ?.let { lookup(it, listOf(CommunitySchema.Submission.ROUTE_OUTLINE)) }
            ?.let { (it as? Asked.Answered)?.value?.records }
            ?: return listings
        return listings.map { listing ->
            val record = records[listing.publication?.submissionId]
                ?.takeIf { it.recordType == CommunitySchema.SUBMISSION }
            val outline = PublishedHikeDocuments.outline(record?.string(CommunitySchema.Submission.ROUTE_OUTLINE))
            if (outline.isEmpty()) listing else listing.copy(route = outline)
        }
    }

    // endregion

    // region A hike

    private suspend fun openHike(
        listing: CommunityListing,
        submissionId: String,
        looked: LookedUp,
        directory: File
    ): PublishedHikeAnswer {
        val listingRecord = looked.records[listing.id]
        val submission = looked.records[submissionId]
        val current = listingRecord?.let(PublishedRecordReader::listing)
        val failure = looked.failures[listing.id] ?: looked.failures[submissionId]
        return when {
            failure != null -> PublishedHikeAnswer.Failed(failure)
            current == null || current.publication?.submissionId != submissionId -> PublishedHikeAnswer.Gone
            submission == null || submission.recordType != CommunitySchema.SUBMISSION -> PublishedHikeAnswer.Gone
            else -> readHike(current, submission, directory)
        }
    }

    /**
     * The hike in [submission]: gone when it has no route file, the file is gone, or it holds no
     * route worth drawing; failed when the file could not be asked for.
     */
    private suspend fun readHike(
        listing: CommunityListing,
        submission: CloudKitRecord,
        directory: File
    ): PublishedHikeAnswer {
        val publication = listing.publication
        val downloaded = submission.asset(CommunitySchema.Submission.ROUTE)
            ?.let { download(it, PublishedHikeDocuments.MAXIMUM_ROUTE_BYTES) }
        val route = (downloaded as? Asked.Answered)?.value
            ?.let { PublishedHikeDocuments.route(it, clock.nowEpochMillis()) }
            .orEmpty()
        return when {
            downloaded is Asked.Refused -> PublishedHikeAnswer.Failed(downloaded.outage)
            publication == null || route.isEmpty() -> PublishedHikeAnswer.Gone
            else -> PublishedHikeAnswer.Loaded(contents(listing, publication, submission, route, directory))
        }
    }

    private suspend fun contents(
        listing: CommunityListing,
        publication: CommunityPublication,
        submission: CloudKitRecord,
        route: List<RouteCoordinate>,
        directory: File
    ): PublishedHikeContents {
        val photos = photosOf(
            record = submission,
            photosField = CommunitySchema.Submission.PHOTOS,
            pinsField = CommunitySchema.Submission.PHOTO_PINS,
            directory = File(directory, "published-${safeName(submission.recordName)}"),
            idPrefix = "community:${submission.recordName}",
            takenOn = publication.hikeDateEpochMillis,
            fallbackSpot = listing.trailhead,
            sharer = SharedPhotoAuthor(
                authorId = publication.authorId,
                name = publication.authorName,
                listingId = listing.id
            )
        )
        return PublishedHikeContents(
            route = route,
            notes = BoundedText.bounded(
                submission.string(CommunitySchema.Submission.TRACK_DESCRIPTION),
                TextBound.NOTES
            ),
            photos = photos
        )
    }

    private suspend fun contributedPhotos(
        listingId: String,
        contribution: PublishedContribution,
        record: CloudKitRecord,
        directory: File
    ): List<CommonsTrailPhoto> {
        val photos = photosOf(
            record = record,
            photosField = CommunitySchema.PhotoSubmission.PHOTOS,
            pinsField = CommunitySchema.PhotoSubmission.PHOTO_PINS,
            directory = File(directory, "contributed-${safeName(contribution.id)}"),
            idPrefix = "community:${contribution.id}",
            takenOn = contribution.publishedAtEpochMillis,
            fallbackSpot = null,
            sharer = SharedPhotoAuthor(
                authorId = contribution.authorId,
                name = contribution.authorName,
                listingId = listingId,
                contributionId = contribution.id
            )
        )
        // A set none of whose photos arrived is not shown, as on iOS.
        return photos.takeIf { set -> set.any { it.localFilePath != null } }.orEmpty()
    }

    /**
     * A record's photos in their published order, each downloaded into [directory] (one that did
     * not download keeps no file), with the spot and time its pin gives. Pins describe photos by
     * position, so when there are not exactly as many pins as photos none is trusted: every photo
     * is then dated [takenOn] and put on no spot.
     */
    @Suppress("LongParameterList")
    private suspend fun photosOf(
        record: CloudKitRecord,
        photosField: String,
        pinsField: String,
        directory: File,
        idPrefix: String,
        takenOn: Long?,
        fallbackSpot: GeoCoordinate?,
        sharer: SharedPhotoAuthor
    ): List<CommonsTrailPhoto> {
        val assets = record.assets(photosField)
        if (assets.isEmpty()) return emptyList()
        val pins = record.asset(pinsField)
            ?.let { download(it, MAXIMUM_PINS_BYTES) }
            ?.let { (it as? Asked.Answered)?.value }
            ?.let(PublishedHikeDocuments::photoPins)
            ?.takeIf { it.size == assets.size }
        return assets.mapIndexed { index, asset ->
            currentCoroutineContext().ensureActive()
            val pin: PublishedPhotoPin? = pins?.get(index)
            val spot = pin?.coordinate
            CommonsTrailPhoto(
                id = "$idPrefix:$index",
                pageId = index,
                coordinate = spot ?: fallbackSpot ?: GeoCoordinate(0.0, 0.0),
                capturedAtEpochMillis = pin?.capturedAtEpochMillis ?: takenOn ?: 0L,
                thumbnailUrl = "",
                credit = CommonsTrailPhoto.sharedCredit(sharer.name),
                localFilePath = asset?.let { downloadPhoto(it, File(directory, "photo-$index.jpeg")) },
                sharedBy = sharer.copy(hasLocation = spot != null)
            )
        }
    }

    private suspend fun downloadPhoto(asset: CloudKitAsset, file: File): String? {
        val bytes = (download(asset, MAXIMUM_PHOTO_BYTES) as? Asked.Answered)?.value ?: return null
        return try {
            file.parentFile?.mkdirs()
            file.writeBytes(bytes)
            file.absolutePath
        } catch (_: IOException) {
            null
        }
    }

    // endregion

    // region Requests

    private suspend fun lookup(recordNames: List<String>, desiredKeys: List<String>): Asked<LookedUp> {
        val body = buildJsonObject {
            putJsonArray("records") {
                recordNames.forEach { name -> add(buildJsonObject { put("recordName", name) }) }
            }
            putJsonArray("desiredKeys") { desiredKeys.forEach { add(JsonPrimitive(it)) } }
        }
        val answer = when (val posted = post(LOOKUP_PATH, body)) {
            is Asked.Refused -> return posted
            is Asked.Answered -> posted.value
        }
        val records = HashMap<String, CloudKitRecord>()
        val failures = HashMap<String, PublishedHikeOutage>()
        for (element in (answer["records"] as? JsonArray).orEmpty()) {
            val record = CloudKitRecord.from(element)
            val error = (element as? JsonObject)?.takeIf { record == null }
            val failed = error?.stringAt("recordName")
            val outage = outageOf(error?.stringAt("serverErrorCode"))
            when {
                record != null -> records[record.recordName] = record
                failed != null && outage != null -> failures[failed] = outage
            }
        }
        return Asked.Answered(LookedUp(records, failures))
    }

    private suspend fun post(path: String, body: JsonObject): Asked<JsonObject> {
        heldBack()?.let { return Asked.Refused(it) }
        val url = site.newBuilder()
            .encodedPath("/")
            .addPathSegments("database/$API_VERSION")
            .addPathSegment(config.containerId)
            .addPathSegment(config.environment)
            .addPathSegments("public/$path")
            .addQueryParameter("ckAPIToken", config.apiToken.orEmpty())
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .post(Json.encodeToString(JsonObject.serializer(), body).toRequestBody(JSON))
            .build()
        return try {
            currentCoroutineContext().ensureActive()
            apiClient.newCall(request).execute().use(::read)
        } catch (_: IOException) {
            Asked.Refused(heldBack() ?: PublishedHikeOutage.UNAVAILABLE)
        }
    }

    private fun read(response: Response): Asked<JsonObject> {
        val text = response.body.boundedBytes(MAXIMUM_ANSWER_BYTES)?.toString(Charsets.UTF_8)
        val json = text?.let(::parsedObject)
        val code = json?.stringAt("serverErrorCode")
        return when {
            response.code == HTTP_OK && json != null && code == null -> Asked.Answered(json)
            else -> {
                val outage = outageOf(code) ?: outageOf(response.code)
                if (outage == PublishedHikeOutage.THROTTLED) waitFor(json, response)
                Asked.Refused(outage)
            }
        }
    }

    /** The asset's bytes, `null` when it is gone or larger than [maximumBytes], or why it could not be asked. */
    private suspend fun download(asset: CloudKitAsset, maximumBytes: Long): Asked<ByteArray?> {
        val held = heldBack()
        val url = asset.downloadUrl.replace(FILE_NAME_PLACEHOLDER, ASSET_FILE_NAME).toHttpUrlOrNull()
            ?.takeIf { (asset.size ?: 0L) <= maximumBytes && assetHosts.allows(it) }
        return when {
            held != null -> Asked.Refused(held)
            url == null -> Asked.Answered(null)
            else -> fetch(url, maximumBytes)
        }
    }

    private suspend fun fetch(url: HttpUrl, maximumBytes: Long): Asked<ByteArray?> {
        val request = Request.Builder().url(url).get().build()
        return try {
            currentCoroutineContext().ensureActive()
            assetClient.newCall(request).execute().use { response ->
                when {
                    response.isSuccessful -> Asked.Answered(response.body.boundedBytes(maximumBytes))
                    response.code == HTTP_NOT_FOUND || response.code == HTTP_GONE -> Asked.Answered(null)
                    else -> Asked.Refused(PublishedHikeOutage.UNAVAILABLE)
                }
            }
        } catch (_: IOException) {
            Asked.Refused(heldBack() ?: PublishedHikeOutage.UNAVAILABLE)
        }
    }

    /** What holds a request back now: no connection or Data Saver, or a wait CloudKit asked for. */
    private fun heldBack(): PublishedHikeOutage? {
        val decision = tileNetworkPolicy.decide(TileNetworkPurpose.INTERACTIVE)
        return when {
            decision is TileNetworkDecision.Denied -> PublishedHikeOutage.OFFLINE
            clock.nowEpochMillis() < waitUntilEpochMillis.get() -> PublishedHikeOutage.THROTTLED
            else -> null
        }
    }

    private fun waitFor(json: JsonObject?, response: Response) {
        val seconds = (json?.get("retryAfter") as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
            ?: response.header("Retry-After")?.trim()?.toLongOrNull()
            ?: DEFAULT_WAIT_SECONDS
        val deadline = clock.nowEpochMillis() + seconds.coerceIn(1L, MAXIMUM_WAIT_SECONDS) * MILLIS_PER_SECOND
        waitUntilEpochMillis.accumulateAndGet(deadline, ::maxOf)
    }

    private fun parsedObject(text: String): JsonObject? = try {
        Json.parseToJsonElement(text) as? JsonObject
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    // endregion

    private sealed interface Asked<out T> {
        data class Answered<T>(val value: T) : Asked<T>

        data class Refused(val outage: PublishedHikeOutage) : Asked<Nothing>
    }

    /** A lookup's answer: the records found, and why each one asked for and not found could not be read. */
    private class LookedUp(val records: Map<String, CloudKitRecord>, val failures: Map<String, PublishedHikeOutage>)

    companion object {
        const val DEFAULT_BASE_URL = "https://api.apple-cloudkit.com"
        const val CALL_TIMEOUT_SECONDS = 30L
        const val ASSET_CALL_TIMEOUT_SECONDS = 60L

        /** The iOS app's bounds on the photos added to one trail. */
        const val MAXIMUM_CONTRIBUTIONS = 20
        const val MAXIMUM_CONTRIBUTED_PHOTOS = 60

        /** Decimals of a degree the searched center is sent at: about 100 m, against a radius of 10 km or more. */
        const val CENTER_DECIMALS = 3

        private const val API_VERSION = "1"
        private const val QUERY_PATH = "records/query"
        private const val LOOKUP_PATH = "records/lookup"
        private const val FILE_NAME_PLACEHOLDER = "\${f}"
        private const val ASSET_FILE_NAME = "asset"
        private const val MAXIMUM_ANSWER_BYTES = 4L * 1024L * 1024L
        private const val MAXIMUM_PINS_BYTES = 1L * 1024L * 1024L
        private const val MAXIMUM_PHOTO_BYTES = 40L * 1024L * 1024L
        private const val DEFAULT_WAIT_SECONDS = 30L
        private const val MAXIMUM_WAIT_SECONDS = 600L
        private const val MILLIS_PER_SECOND = 1_000L
        private const val HTTP_OK = 200
        private const val HTTP_NOT_FOUND = 404
        private const val HTTP_GONE = 410
        private val JSON = "application/json; charset=utf-8".toMediaType()

        /** 10 to the [CENTER_DECIMALS]. */
        private const val CENTER_SCALE = 1_000.0

        private fun rounded(degrees: Double): Double = Math.round(degrees * CENTER_SCALE) / CENTER_SCALE

        private fun safeName(recordName: String): String = recordName.replace(Regex("[^A-Za-z0-9_-]"), "_")

        /**
         * What a CloudKit error code means here. A sign-in asked for, a token refused or a
         * permission denied are all refusals: this app never signs anyone in.
         */
        internal fun outageOf(serverErrorCode: String?): PublishedHikeOutage? = when (serverErrorCode) {
            null, "NOT_FOUND", "ZONE_NOT_FOUND" -> null
            "THROTTLED", "TRY_AGAIN_LATER", "QUOTA_EXCEEDED" -> PublishedHikeOutage.THROTTLED
            "AUTHENTICATION_REQUIRED", "AUTHENTICATION_FAILED", "ACCESS_DENIED" -> PublishedHikeOutage.REFUSED
            else -> PublishedHikeOutage.UNAVAILABLE
        }

        internal fun outageOf(httpCode: Int): PublishedHikeOutage = when (httpCode) {
            HTTP_TOO_MANY_REQUESTS, HTTP_SERVICE_UNAVAILABLE, HTTP_QUOTA_EXCEEDED -> PublishedHikeOutage.THROTTLED
            HTTP_UNAUTHORIZED, HTTP_FORBIDDEN, HTTP_AUTHENTICATION_REQUIRED -> PublishedHikeOutage.REFUSED
            else -> PublishedHikeOutage.UNAVAILABLE
        }

        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_QUOTA_EXCEEDED = 413
        private const val HTTP_AUTHENTICATION_REQUIRED = 421
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private const val HTTP_SERVICE_UNAVAILABLE = 503
    }
}

/** The whole body, or `null` when it is longer than [maxBytes]; at most `maxBytes + 1` bytes are read. */
private fun ResponseBody.boundedBytes(maxBytes: Long): ByteArray? {
    if (contentLength() > maxBytes) return null
    val source = source()
    return if (source.request(maxBytes + 1)) null else source.buffer.readByteArray()
}

/**
 * Which addresses a published hike's files may be downloaded from: by default only Apple's own
 * hosts, over HTTPS, so no record can send the app to download from anywhere else.
 */
fun interface CloudKitAssetHosts {
    fun allows(url: HttpUrl): Boolean

    companion object {
        private val APPLE_HOST_SUFFIXES = listOf("apple-cloudkit.com", "icloud-content.com", "icloud.com", "apple.com")

        val APPLE = CloudKitAssetHosts { url ->
            url.isHttps && APPLE_HOST_SUFFIXES.any { suffix -> url.host == suffix || url.host.endsWith(".$suffix") }
        }
    }
}
