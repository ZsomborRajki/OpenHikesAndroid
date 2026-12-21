package app.openhikes.core.network

import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.places.CommonsApiException
import app.openhikes.core.common.places.CommonsImageInfoResult
import app.openhikes.core.common.places.CommonsPhotoQuery
import app.openhikes.core.model.CommonsAreaPhotoAnswer
import app.openhikes.core.model.CommonsAreaPhotos
import app.openhikes.core.model.CommonsPhotoCandidate
import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.CommonsPhotoFile
import app.openhikes.core.model.CommonsPhotoSource
import app.openhikes.core.model.CommonsRouteProgress
import app.openhikes.core.model.CommonsRouteUnansweredException
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.CommonsTrailPhotos
import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.RetryAfterParser
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TileNetworkPurpose
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Process-wide single-flight gate for Wikimedia Commons Action API requests honoring Wikimedia's
 * robot policy (one Action API request in flight across the entire app) and shared 429 cooldown.
 */
@Singleton
class CommonsRequestGate @Inject constructor(private val clock: OpenHikesClock) {
    private val apiSemaphore = Semaphore(1)
    private val blockedUntilEpochMillis = AtomicLong(0L)

    fun isCoolingDown(): Boolean = clock.nowEpochMillis() < blockedUntilEpochMillis.get()

    fun recordRateLimit(retryAfterHeader: String? = null) {
        val now = clock.nowEpochMillis()
        val parsed = RetryAfterParser.parseDelayMillis(
            statusCode = RetryAfterParser.HTTP_TOO_MANY_REQUESTS,
            headerValue = retryAfterHeader,
            nowEpochMillis = now
        )
        val deadline = now + (parsed ?: DEFAULT_COOLDOWN_MILLIS)
        blockedUntilEpochMillis.accumulateAndGet(deadline, ::maxOf)
    }

    suspend fun <T> withApiPermit(block: suspend () -> T): T = apiSemaphore.withPermit { block() }

    companion object {
        private const val DEFAULT_COOLDOWN_MILLIS = 30_000L
    }
}

/**
 * Live Wikimedia Commons photograph source backing curated trail strips and Community map areas.
 *
 * Enforces `TileNetworkPolicy.INTERACTIVE` (no requests when offline or under Data Saver),
 * single-flight Action API access via [CommonsRequestGate], strict `HTTPS` + [CommonsPhotoQuery.IMAGE_HOSTS]
 * thumbnail validation, positive/negative disk metadata caching, and atomic staging writes.
 */
@Singleton
@Suppress("LongParameterList", "TooManyFunctions")
class HttpCommonsPhotoSource @Inject constructor(
    @TileOkHttpClient private val httpClient: OkHttpClient,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val gate: CommonsRequestGate,
    private val clock: OpenHikesClock,
    @CommonsPhotoMetaDir private val metaCacheDir: File,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : CommonsPhotoSource {
    private val downloadGate = Semaphore(PARALLEL_DOWNLOADS)
    private val json = Json { ignoreUnknownKeys = true }
    private val metaCache = CacheDirectory(metaCacheDir, META_EXT, clock)

    override suspend fun photosAlongRoute(
        route: List<RouteCoordinate>,
        stagingDirectoryPath: String
    ): List<CommonsTrailPhoto> = findRoutePhotos(route, stagingDirectoryPath, onProgress = null)

    override suspend fun photosAlongRoute(
        route: List<RouteCoordinate>,
        stagingDirectoryPath: String,
        onProgress: suspend (CommonsRouteProgress) -> Unit
    ): List<CommonsTrailPhoto> = findRoutePhotos(route, stagingDirectoryPath, onProgress)

    private suspend fun findRoutePhotos(
        route: List<RouteCoordinate>,
        stagingDirectoryPath: String,
        onProgress: (suspend (CommonsRouteProgress) -> Unit)?
    ): List<CommonsTrailPhoto> {
        val plan = planRoutePhotos(route)
        val landed = if (plan.photos.isEmpty()) {
            emptyList()
        } else {
            onProgress?.invoke(CommonsRouteProgress.Picked(plan.photos.size))
            downloadOrdered(plan.photos, File(stagingDirectoryPath), onProgress)
        }
        // None is an answer only when everything asked about was answered and nothing picked
        // failed to arrive: a hike's first open keeps an answer of none and never asks again.
        if (landed.isEmpty() && (plan.photos.isNotEmpty() || !plan.isAnswered)) {
            throw CommonsRouteUnansweredException()
        }
        return landed
    }

    private suspend fun planRoutePhotos(route: List<RouteCoordinate>): RoutePlan {
        val profile = route.takeIf { it.size >= 2 }
            ?.let(RouteProfile::from)
            ?.takeIf { it.totalDistanceMeters > 0.0 }
        return when {
            // A route with no length has nothing along it: that is an answer.
            profile == null -> RoutePlan(photos = emptyList(), isAnswered = true)
            !canIssueNetworkRequest() -> RoutePlan(photos = emptyList(), isAnswered = false)
            else -> askAlongRoute(route, profile)
        }
    }

    private suspend fun askAlongRoute(route: List<RouteCoordinate>, profile: RouteProfile): RoutePlan {
        val search = collectRouteCandidates(route)
        val placed = search.candidates
            .takeIf { it.isNotEmpty() }
            ?.let { CommonsTrailPhotos.placed(it, profile) }
            .orEmpty()
        val described = if (placed.isEmpty()) DescribedFiles.NONE else resolveImageInfo(placed.map { it.pageId })
        val metadata = described.files
        val qualified = placed.filter { it.pageId in metadata }
        val authors = metadata.mapNotNull { (id, file) -> file.credit.author?.let { id to it } }.toMap()
        val chosen = CommonsTrailPhotos.chosen(
            placed = qualified,
            authors = authors,
            limit = CommonsTrailPhotos.PHOTO_LIMIT,
            routeLengthMeters = profile.totalDistanceMeters
        )
        val photos = chosen.mapNotNull { spot ->
            metadata[spot.pageId]?.let { file ->
                CommonsTrailPhoto(
                    id = CommonsTrailPhoto.idForPage(spot.pageId),
                    pageId = spot.pageId,
                    coordinate = spot.coordinate,
                    capturedAtEpochMillis = file.capturedAtEpochMillis,
                    thumbnailUrl = file.thumbnailUrl,
                    credit = file.credit,
                    distanceAlongRouteMeters = spot.distanceAlongRouteMeters
                )
            }
        }
        return RoutePlan(photos = photos, isAnswered = search.everyStretchAnswered && described.isComplete)
    }

    override suspend fun photosInArea(
        area: CommunitySearchArea,
        stagingDirectoryPath: String
    ): List<CommonsTrailPhoto> {
        val planned = planAreaPhotos(area)
        return downloadOrdered(planned, File(stagingDirectoryPath))
    }

    /**
     * Like [photosInArea], but a question that could not be asked says why: refused by the app's
     * network policy (offline, or Data Saver on a metered network) is offline, a cooldown after
     * Commons asked us to wait is rate limited, and an area search that went unanswered is
     * unavailable. Only an answered search that found nothing is an answer of none.
     */
    override suspend fun areaPhotos(area: CommunitySearchArea, stagingDirectoryPath: String): CommonsAreaPhotoAnswer {
        areaRefusal()?.let { refusal -> return CommonsAreaPhotoAnswer.Unanswered(refusal) }
        val asked = CommonsAreaPhotos.asked(area)
        val search = fetchGeosearch(asked)
        return if (search.answered) {
            val planned = chooseAreaPhotos(asked, search.candidates)
            val landed = downloadOrdered(planned, File(stagingDirectoryPath))
            CommonsAreaPhotoAnswer.Photos(landed)
        } else {
            CommonsAreaPhotoAnswer.Unanswered(areaRefusal() ?: PlaceSearchOutage.UNAVAILABLE)
        }
    }

    private fun areaRefusal(): PlaceSearchOutage? = when {
        !tileNetworkPolicy.decide(TileNetworkPurpose.INTERACTIVE).isAllowed -> PlaceSearchOutage.OFFLINE
        gate.isCoolingDown() -> PlaceSearchOutage.RATE_LIMITED
        else -> null
    }

    private suspend fun planAreaPhotos(area: CommunitySearchArea): List<CommonsTrailPhoto> {
        if (!canIssueNetworkRequest()) return emptyList()
        val asked = CommonsAreaPhotos.asked(area)
        return chooseAreaPhotos(asked, fetchGeosearch(asked).candidates)
    }

    private suspend fun chooseAreaPhotos(
        asked: CommunitySearchArea,
        candidates: List<CommonsPhotoCandidate>
    ): List<CommonsTrailPhoto> {
        val preSpread = CommonsAreaPhotos.spread(
            candidates = candidates,
            area = asked,
            limit = AREA_CANDIDATE_PREFILTER_LIMIT
        )
        val metadata = if (preSpread.isEmpty()) emptyMap() else resolveImageInfo(preSpread.map { it.pageId }).files
        val qualified = preSpread.filter { it.pageId in metadata }
        val authors = metadata.mapNotNull { (id, file) -> file.credit.author?.let { id to it } }.toMap()
        val chosen = CommonsAreaPhotos.chosen(
            candidates = qualified,
            authors = authors,
            area = asked,
            limit = CommonsAreaPhotos.PHOTO_LIMIT
        )
        return chosen.mapNotNull { spot ->
            metadata[spot.pageId]?.let { file ->
                CommonsTrailPhoto(
                    id = CommonsTrailPhoto.idForPage(spot.pageId),
                    pageId = spot.pageId,
                    coordinate = spot.coordinate,
                    capturedAtEpochMillis = file.capturedAtEpochMillis,
                    thumbnailUrl = file.thumbnailUrl,
                    credit = file.credit
                )
            }
        }
    }

    override suspend fun downloadPhoto(photo: CommonsTrailPhoto, stagingDirectoryPath: String): CommonsTrailPhoto? {
        if (!canIssueNetworkRequest() || !isAllowedImageUrl(photo.thumbnailUrl)) return null
        return downloadSingle(photo, File(stagingDirectoryPath))
    }

    private suspend fun collectRouteCandidates(route: List<RouteCoordinate>): RouteCandidates {
        val found = ArrayList<CommonsPhotoCandidate>()
        var consecutiveUnreachable = 0
        // Whether Commons answered every stretch's geosearch, which decides whether finding
        // nothing is an answer. Not whether it was reached: a busy, refused or garbled answer
        // reached it and answered nothing.
        var everyStretchAnswered = true
        for (area in CommonsTrailPhotos.areas(route)) {
            currentCoroutineContext().ensureActive()
            if (!canIssueNetworkRequest() || consecutiveUnreachable >= UNREACHABLE_BREAKER_LIMIT) {
                everyStretchAnswered = false
                break
            }
            val search = fetchGeosearch(area)
            found.addAll(search.candidates)
            if (!search.answered) everyStretchAnswered = false
            consecutiveUnreachable = if (search.reachedCommons) 0 else consecutiveUnreachable + 1
        }
        return RouteCandidates(found, everyStretchAnswered)
    }

    private suspend fun fetchGeosearch(area: CommunitySearchArea): GeosearchOutcome {
        val url = CommonsPhotoQuery.geosearchUrl(area.center, area.radiusMeters)
        return gate.withApiPermit {
            withContext(ioDispatcher) {
                if (!canIssueNetworkRequest()) {
                    GeosearchOutcome(emptyList(), reachedCommons = false, answered = false)
                } else {
                    executeGeosearch(url)
                }
            }
        }
    }

    private fun executeGeosearch(url: String): GeosearchOutcome = try {
        val request = Request.Builder().url(url).header("Accept", "application/json").get().build()
        httpClient.newCall(request).execute().use { response ->
            when (response.code) {
                HTTP_OK -> decodeGeosearch(response.body.bytes())
                RetryAfterParser.HTTP_TOO_MANY_REQUESTS -> {
                    gate.recordRateLimit(response.header(RETRY_AFTER_HEADER))
                    GeosearchOutcome(emptyList(), reachedCommons = true, answered = false)
                }
                else -> GeosearchOutcome(emptyList(), reachedCommons = true, answered = false)
            }
        }
    } catch (_: IOException) {
        GeosearchOutcome(emptyList(), reachedCommons = false, answered = false)
    }

    private fun decodeGeosearch(bytes: ByteArray): GeosearchOutcome = try {
        GeosearchOutcome(CommonsPhotoQuery.decodeGeosearchCandidates(bytes), reachedCommons = true, answered = true)
    } catch (apiError: CommonsApiException) {
        if (apiError.isBusy) gate.recordRateLimit()
        GeosearchOutcome(emptyList(), reachedCommons = true, answered = false)
    } catch (_: IllegalArgumentException) {
        GeosearchOutcome(emptyList(), reachedCommons = true, answered = false)
    }

    private suspend fun resolveImageInfo(pageIds: List<Int>): DescribedFiles {
        val unique = pageIds.filter { it > 0 }.distinct()
        if (unique.isEmpty()) return DescribedFiles.NONE
        val cached = withContext(ioDispatcher) { readMetaCache(unique) }
        val resolved = LinkedHashMap<Int, CommonsPhotoFile>()
        val missing = ArrayList<Int>()
        for (id in unique) {
            when (val entry = cached[id]) {
                is CachedMetaEntry.Valid -> resolved[id] = entry.file
                CachedMetaEntry.Rejected -> Unit
                null -> missing.add(id)
            }
        }
        // Whether every page has an answer, kept or fresh: a page answered with a thumbnail error,
        // or one the answer was silent about, has none.
        var isComplete = true
        for (batch in missing.chunked(CommonsPhotoQuery.IMAGEINFO_BATCH_LIMIT)) {
            currentCoroutineContext().ensureActive()
            if (!canIssueNetworkRequest()) {
                isComplete = false
                break
            }
            val fetched = fetchImageInfoBatch(batch)
            if (fetched != null) {
                val byId = fetched.files.associateBy { it.pageId }
                resolved.putAll(byId)
                withContext(ioDispatcher) { writeMetaCache(fetched, byId) }
            }
            if (fetched == null || !fetched.answeredPageIds.containsAll(batch)) isComplete = false
        }
        return DescribedFiles(resolved, isComplete)
    }

    private suspend fun fetchImageInfoBatch(pageIds: List<Int>): CommonsImageInfoResult? {
        val url = CommonsPhotoQuery.imageInfoUrl(pageIds) ?: return null
        return gate.withApiPermit {
            withContext(ioDispatcher) {
                if (!canIssueNetworkRequest()) null else executeImageInfo(url)
            }
        }
    }

    private fun executeImageInfo(url: String): CommonsImageInfoResult? = try {
        val request = Request.Builder().url(url).header("Accept", "application/json").get().build()
        httpClient.newCall(request).execute().use { response ->
            when (response.code) {
                HTTP_OK -> decodeImageInfo(response.body.bytes())
                RetryAfterParser.HTTP_TOO_MANY_REQUESTS -> {
                    gate.recordRateLimit(response.header(RETRY_AFTER_HEADER))
                    null
                }
                else -> null
            }
        }
    } catch (_: IOException) {
        null
    }

    private fun decodeImageInfo(bytes: ByteArray): CommonsImageInfoResult? = try {
        CommonsPhotoQuery.decodeImageInfo(bytes)
    } catch (apiError: CommonsApiException) {
        if (apiError.isBusy) gate.recordRateLimit()
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private suspend fun downloadOrdered(
        planned: List<CommonsTrailPhoto>,
        stagingDir: File,
        onProgress: (suspend (CommonsRouteProgress) -> Unit)? = null
    ): List<CommonsTrailPhoto> {
        if (planned.isEmpty()) return emptyList()
        val staged = arrayOfNulls<CommonsTrailPhoto>(planned.size)
        val claimed = BooleanArray(planned.size)
        var completed = false
        try {
            coroutineScope {
                val arrivals = Channel<Int>(planned.size)
                planned.forEachIndexed { index, photo ->
                    launch {
                        downloadGate.withPermit {
                            // Track the file before cancellation can drop a dispatched result.
                            downloadSingle(photo, stagingDir) { staged[index] = it }
                        }
                        arrivals.send(index)
                    }
                }
                repeat(planned.size) {
                    val index = arrivals.receive()
                    val photo = staged[index]
                    if (photo != null && onProgress != null) {
                        ensureActive()
                        onProgress(CommonsRouteProgress.Landed(photo))
                        claimed[index] = true
                    }
                }
            }
            completed = true
        } finally {
            if (!completed) {
                // The workers have stopped. Keep only the files already handed to the caller.
                withContext(NonCancellable + ioDispatcher) {
                    staged.forEachIndexed { index, photo ->
                        if (!claimed[index]) photo?.localFilePath?.let { File(it).delete() }
                    }
                }
            }
        }
        return staged.filterNotNull()
    }

    private suspend fun downloadSingle(
        photo: CommonsTrailPhoto,
        stagingDir: File,
        onStaged: (CommonsTrailPhoto) -> Unit = {}
    ): CommonsTrailPhoto? =
        withContext(ioDispatcher) {
            if (!isAllowedImageUrl(photo.thumbnailUrl) || !canIssueNetworkRequest()) return@withContext null
            val bytes = try {
                val request = Request.Builder().url(photo.thumbnailUrl).get().build()
                httpClient.executeCancellably(request) { response ->
                    when (response.code) {
                        HTTP_OK -> response.body.bytes()
                        RetryAfterParser.HTTP_TOO_MANY_REQUESTS -> {
                            gate.recordRateLimit(response.header(RETRY_AFTER_HEADER))
                            null
                        }
                        else -> null
                    }
                }
            } catch (_: IOException) {
                null
            } ?: return@withContext null
            if (!CommonsPhotoQuery.isValidImageBytes(bytes)) return@withContext null
            currentCoroutineContext().ensureActive()
            val target = writeStagedImage(stagingDir, photo.pageId, bytes) ?: return@withContext null
            photo.copy(localFilePath = target.absolutePath).also(onStaged)
        }

    private fun writeStagedImage(stagingDir: File, pageId: Int, bytes: ByteArray): File? {
        if (pageId <= 0) return null
        val target = File(stagingDir, "commons_$pageId.jpg")
        var tempFile: File? = null
        return runCatching {
            if (!stagingDir.exists()) stagingDir.mkdirs()
            val uniqueTmp = Files.createTempFile(stagingDir.toPath(), "${target.name}.", ".tmp").toFile()
            tempFile = uniqueTmp
            FileOutputStream(uniqueTmp).use { out ->
                out.write(bytes)
                out.flush()
            }
            try {
                Files.move(
                    uniqueTmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(uniqueTmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            tempFile = null
            target
        }.onFailure { tempFile?.delete() }.getOrNull()
    }

    private fun readMetaCache(pageIds: List<Int>): Map<Int, CachedMetaEntry> {
        metaCache.open()
        if (!metaCacheDir.isDirectory) return emptyMap()
        val now = clock.nowEpochMillis()
        val found = HashMap<Int, CachedMetaEntry>(pageIds.size)
        for (id in pageIds) {
            val file = safeMetaFile(id)?.takeIf {
                it.isFile &&
                    (now - it.lastModified()) in 0L..META_CACHE_LIFETIME_MILLIS
            }
            val record = file?.let {
                runCatching { json.decodeFromString<CachedMetaRecord>(it.readText()) }.getOrNull()
            }
            if (record != null) {
                found[id] = record.toEntry(id)
            }
        }
        return found
    }

    private fun writeMetaCache(result: CommonsImageInfoResult, byId: Map<Int, CommonsPhotoFile>) {
        if (result.answeredPageIds.isEmpty()) return
        for (pageId in result.answeredPageIds) {
            val name = metaName(pageId) ?: continue
            val record = runCatching { json.encodeToString(CachedMetaRecord.from(byId[pageId])) }.getOrNull()
            if (record != null) metaCache.write(name, record.encodeToByteArray())
        }
        metaCache.trim(MAX_META_CACHE_FILES)
    }

    private fun safeMetaFile(pageId: Int): File? = metaName(pageId)?.let(metaCache::file)

    private fun metaName(pageId: Int): String? = if (pageId > 0) "page_$pageId" else null

    private fun canIssueNetworkRequest(): Boolean =
        tileNetworkPolicy.decide(TileNetworkPurpose.INTERACTIVE).isAllowed && !gate.isCoolingDown()

    private data class GeosearchOutcome(
        val candidates: List<CommonsPhotoCandidate>,
        val reachedCommons: Boolean,
        val answered: Boolean
    )

    private class RouteCandidates(val candidates: List<CommonsPhotoCandidate>, val everyStretchAnswered: Boolean)

    private class DescribedFiles(val files: Map<Int, CommonsPhotoFile>, val isComplete: Boolean) {
        companion object {
            val NONE = DescribedFiles(emptyMap(), isComplete = true)
        }
    }

    /** The photos picked along a route, and whether Commons answered about all of it. */
    private class RoutePlan(val photos: List<CommonsTrailPhoto>, val isAnswered: Boolean)

    private sealed interface CachedMetaEntry {
        data class Valid(val file: CommonsPhotoFile) : CachedMetaEntry

        data object Rejected : CachedMetaEntry
    }

    @Serializable
    private data class CachedMetaRecord(
        val rejected: Boolean,
        val thumbnailUrl: String? = null,
        val capturedAtEpochMillis: Long = 0L,
        val credit: CommonsPhotoCredit? = null
    ) {
        fun toEntry(pageId: Int): CachedMetaEntry {
            val url = thumbnailUrl
            val resolvedCredit = credit
            return if (!rejected && url != null && resolvedCredit != null) {
                CachedMetaEntry.Valid(
                    CommonsPhotoFile(
                        pageId = pageId,
                        thumbnailUrl = url,
                        capturedAtEpochMillis = capturedAtEpochMillis,
                        credit = resolvedCredit
                    )
                )
            } else {
                CachedMetaEntry.Rejected
            }
        }

        companion object {
            fun from(file: CommonsPhotoFile?): CachedMetaRecord = if (file == null) {
                CachedMetaRecord(rejected = true)
            } else {
                CachedMetaRecord(
                    rejected = false,
                    thumbnailUrl = file.thumbnailUrl,
                    capturedAtEpochMillis = file.capturedAtEpochMillis,
                    credit = file.credit
                )
            }
        }
    }

    companion object {
        const val META_CACHE_DIR_NAME = "commons_photo_meta"
        const val MAX_META_CACHE_FILES = 1_000
        private const val PARALLEL_DOWNLOADS = 4
        private const val UNREACHABLE_BREAKER_LIMIT = 2
        private const val AREA_CANDIDATE_PREFILTER_LIMIT = 50
        private const val META_CACHE_LIFETIME_MILLIS = 30L * 24L * 60L * 60L * 1000L
        private const val META_EXT = ".json"
        private const val RETRY_AFTER_HEADER = "Retry-After"
        private const val HTTP_OK = 200

        internal fun isAllowedImageUrl(raw: String): Boolean {
            val uri = runCatching { URI(raw) }.getOrNull() ?: return false
            val scheme = uri.scheme?.lowercase(Locale.ROOT)
            val host = uri.host?.lowercase(Locale.ROOT)
            return scheme == "https" && host != null && host in CommonsPhotoQuery.IMAGE_HOSTS
        }
    }
}
