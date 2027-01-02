package app.openhikes.core.network

import app.openhikes.core.model.CommonsAreaPhotoAnswer
import app.openhikes.core.model.CommonsRouteProgress
import app.openhikes.core.model.CommonsRouteUnansweredException
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.nio.file.Files
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HttpCommonsPhotoSourceTest {
    private lateinit var server: MockWebServer
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        tempDir = Files.createTempDirectory("commons-photos-test").toFile()
    }

    @After
    fun tearDown() {
        server.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun fetchesRoutePhotosReportsProgressSkipsThumbErrorWithoutNegativeCaching() = runTest {
        val imageInfoCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val target = request.target
                return when {
                    target.contains("list=geosearch") ->
                        MockResponse.Builder().code(200).body(GEOSEARCH_JSON).build()
                    target.contains("prop=imageinfo") -> {
                        val call = imageInfoCalls.incrementAndGet()
                        val body = if (call == 1) IMAGEINFO_WITH_THUMBERROR_JSON else IMAGEINFO_FALLS_VALID_JSON
                        MockResponse.Builder().code(200).body(body).build()
                    }
                    target.contains("/thumb/") ->
                        MockResponse.Builder()
                            .code(200)
                            .addHeader("Content-Type", "image/jpeg")
                            .body(Buffer().write(CommunityTestFixtures.TINY_JPEG_BYTES))
                            .build()
                    else -> MockResponse.Builder().code(404).build()
                }
            }
        }

        val source = createSource(allowsNetwork = true, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
        val stagingDir = File(tempDir, "staging").apply { mkdirs() }
        val progressEvents = mutableListOf<CommonsRouteProgress>()
        val route = listOf(
            RouteCoordinate(47.6680, 13.0250),
            RouteCoordinate(47.6740, 13.0190),
            RouteCoordinate(47.6810, 13.0120)
        )

        val first = source.photosAlongRoute(route, stagingDir.absolutePath) { progressEvents.add(it) }
        assertThat(first).hasSize(1)
        assertThat(first.single().pageId).isEqualTo(9001)
        assertThat(first.single().credit.author).isEqualTo("Clara Berg")
        assertThat(File(first.single().localFilePath!!).isFile).isTrue()
        assertThat(progressEvents.filterIsInstance<CommonsRouteProgress.Picked>().single().photos.map { it.id })
            .containsExactly(CommonsTrailPhoto.idForPage(9001))
        assertThat(progressEvents.filterIsInstance<CommonsRouteProgress.Landed>()).hasSize(1)

        // Second query re-asks imageinfo for page 9002 (because thumberror was NOT negative-cached) and now gets both!
        val second = source.photosAlongRoute(route, stagingDir.absolutePath)
        assertThat(second.map { it.pageId }).containsExactly(9001, 9002).inOrder()
        assertThat(imageInfoCalls.get()).isEqualTo(2)
    }

    @Test
    fun deliversTheFirstPhotoWhileTheLastThumbnailIsHeld() = runTest(timeout = 15.seconds) {
        checkHeldThumbnail(heldFile = "Gorge.jpg", firstPage = 9002, walkingOrder = listOf(9002, 9001))
    }

    @Test
    fun reportsReversedCompletionsButReturnsWalkingOrder() = runTest(timeout = 15.seconds) {
        checkHeldThumbnail(heldFile = "Falls.jpg", firstPage = 9001, walkingOrder = listOf(9002, 9001))
    }

    @Test
    fun keepsTheSuccessfulThumbnailWhenTheOtherFails() = runTest(timeout = 15.seconds) {
        checkHeldThumbnail(heldFile = "Gorge.jpg", firstPage = 9002, walkingOrder = listOf(9002), heldCode = 500)
    }

    @Test
    fun cancellationKeepsTheDeliveredFileAndStopsTheHeldDownload() = runTest(timeout = 15.seconds) {
        val held = HeldThumbnail("Falls.jpg")
        server.dispatcher = held
        val staging = File(tempDir, "staging")
        val first = CompletableDeferred<CommonsRouteProgress.Landed>()
        Executors.newFixedThreadPool(2).asCoroutineDispatcher().use { io ->
            val search = async {
                createSource(allowsNetwork = true, ioDispatcher = io)
                    .photosAlongRoute(ROUTE, staging.absolutePath) { progress ->
                        if (progress is CommonsRouteProgress.Landed) check(first.complete(progress))
                    }
            }
            try {
                held.requested.await()
                val landed = first.await().photo
                search.cancelAndJoin()
                assertThat(search.isCancelled).isTrue()
                assertThat(staging.listFiles().orEmpty().toList()).containsExactly(File(landed.localFilePath!!))
            } finally {
                held.release.countDown()
            }
        }
    }

    @Test
    fun cancellationRemovesUnclaimedFilesWhileTheOnlyConsumerIsSuspended() = runTest {
        server.dispatcher = HeldThumbnail()
        val source = createSource(allowsNetwork = true, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
        val staging = File(tempDir, "staging")
        val landings = mutableListOf<Int>()
        val search = launch {
            source.photosAlongRoute(ROUTE, staging.absolutePath) { progress ->
                if (progress is CommonsRouteProgress.Landed) {
                    landings.add(progress.photo.pageId)
                    awaitCancellation()
                }
            }
        }

        runCurrent()
        assertThat(staging.listFiles().orEmpty().toList()).hasSize(2)
        assertThat(landings).hasSize(1)

        search.cancelAndJoin()

        assertThat(staging.listFiles().orEmpty().toList()).isEmpty()
    }

    private suspend fun checkHeldThumbnail(
        heldFile: String,
        firstPage: Int,
        walkingOrder: List<Int>,
        heldCode: Int = 200
    ) = coroutineScope {
        val held = HeldThumbnail(heldFile, heldCode)
        server.dispatcher = held
        val progress = Channel<CommonsRouteProgress>(capacity = 3)
        val staging = File(tempDir, "staging")
        Executors.newFixedThreadPool(2).asCoroutineDispatcher().use { io ->
            val search = async {
                createSource(allowsNetwork = true, ioDispatcher = io)
                    .photosAlongRoute(ROUTE.asReversed(), staging.absolutePath) { progress.send(it) }
            }
            try {
                val picked = progress.receive() as CommonsRouteProgress.Picked
                assertThat(picked.photos.map { it.id }).isEqualTo(REVERSED_ROUTE_PHOTO_IDS)
                assertThat(picked.photos.mapNotNull { it.localFilePath }).isEmpty()
                held.requested.await()
                val landed = progress.receive() as CommonsRouteProgress.Landed
                assertThat(landed.photo.pageId).isEqualTo(firstPage)
                assertThat(File(landed.photo.localFilePath!!).isFile).isTrue()
                assertThat(search.isCompleted).isFalse()
            } finally {
                held.release.countDown()
            }
            val finalPages = search.await().map { it.pageId }
            assertThat(finalPages).containsExactlyElementsIn(walkingOrder).inOrder()
            val otherEvents = generateSequence { progress.tryReceive().getOrNull() }
                .map { (it as CommonsRouteProgress.Landed).photo.pageId }.toList()
            assertThat(otherEvents).containsExactlyElementsIn(walkingOrder.filterNot { it == firstPage }).inOrder()
        }
    }

    private class HeldThumbnail(private val file: String? = null, private val code: Int = 200) : Dispatcher() {
        val requested = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)

        override fun dispatch(request: RecordedRequest): MockResponse = when {
            request.target.contains("list=geosearch") -> MockResponse(body = GEOSEARCH_JSON)
            request.target.contains("prop=imageinfo") -> MockResponse(body = IMAGEINFO_ROUTE_JSON)
            file != null && request.target.contains(file) -> {
                requested.complete(Unit)
                release.await()
                thumbnailResponse(code)
            }
            request.target.contains("/thumb/") -> thumbnailResponse(200)
            else -> MockResponse(code = 404)
        }

        private fun thumbnailResponse(code: Int): MockResponse = MockResponse.Builder()
            .code(code)
            .body(Buffer().write(CommunityTestFixtures.TINY_JPEG_BYTES))
            .build()
    }

    @Test
    fun refusesRequestsWhenDataSaverOrOfflineBlocksInteractivePolicy() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse.Builder().code(200).body(GEOSEARCH_JSON).build()
        }
        val source = createSource(allowsNetwork = false, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
        val stagingDir = File(tempDir, "staging_offline").apply { mkdirs() }
        val route = listOf(
            RouteCoordinate(47.6680, 13.0250),
            RouteCoordinate(47.6740, 13.0190)
        )

        val result = runCatching { source.photosAlongRoute(route, stagingDir.absolutePath) }
        // Not asked is not an answer of none, so a hike's first open asks again later.
        assertThat(result.exceptionOrNull()).isInstanceOf(CommonsRouteUnansweredException::class.java)
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun answersNoneOnlyWhenEveryStretchWasAnsweredAndNothingPickedWentMissing() = runTest {
        var geosearchBody = EMPTY_GEOSEARCH_JSON
        var geosearchCode = 200
        var thumbnailCode = 200
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val target = request.target
                return when {
                    target.contains("list=geosearch") ->
                        MockResponse.Builder().code(geosearchCode).body(geosearchBody).build()
                    target.contains("prop=imageinfo") ->
                        MockResponse.Builder().code(200).body(IMAGEINFO_FALLS_VALID_JSON).build()
                    target.contains("/thumb/") -> MockResponse.Builder().code(thumbnailCode).build()
                    else -> MockResponse.Builder().code(404).build()
                }
            }
        }
        val source = createSource(allowsNetwork = true, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
        val stagingDir = File(tempDir, "staging_answers").apply { mkdirs() }
        val route = listOf(
            RouteCoordinate(47.6680, 13.0250),
            RouteCoordinate(47.6740, 13.0190),
            RouteCoordinate(47.6810, 13.0120)
        )

        // Every stretch answered, with nothing there: an answer of none.
        assertThat(source.photosAlongRoute(route, stagingDir.absolutePath)).isEmpty()

        // A busy geosearch reached Commons and answered nothing.
        geosearchCode = 503
        val busy = runCatching { source.photosAlongRoute(route, stagingDir.absolutePath) }
        assertThat(busy.exceptionOrNull()).isInstanceOf(CommonsRouteUnansweredException::class.java)

        // A photo was picked and never arrived.
        geosearchCode = 200
        geosearchBody = GEOSEARCH_JSON
        thumbnailCode = 500
        val missing = runCatching { source.photosAlongRoute(route, stagingDir.absolutePath) }
        assertThat(missing.exceptionOrNull()).isInstanceOf(CommonsRouteUnansweredException::class.java)
    }

    @Test
    fun anAreaThatCouldNotBeAskedSaysWhyRatherThanAnsweringNone() = runTest {
        var geosearchCode = 200
        var geosearchBody = EMPTY_GEOSEARCH_JSON
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.target.contains("list=geosearch") ->
                    MockResponse.Builder().code(geosearchCode).body(geosearchBody).build()
                request.target.contains("prop=imageinfo") ->
                    MockResponse.Builder().code(200).body(IMAGEINFO_FALLS_VALID_JSON).build()
                request.target.contains("/thumb/") ->
                    MockResponse.Builder()
                        .code(200)
                        .addHeader("Content-Type", "image/jpeg")
                        .body(Buffer().write(CommunityTestFixtures.TINY_JPEG_BYTES))
                        .build()
                else -> MockResponse.Builder().code(404).build()
            }
        }
        val stagingDir = File(tempDir, "staging_area").apply { mkdirs() }
        val area = CommunitySearchArea(center = GeoCoordinate(47.6740, 13.0190), radiusMeters = 2_000.0)
        val offline = createSource(allowsNetwork = false, ioDispatcher = UnconfinedTestDispatcher(testScheduler))

        assertThat(offline.areaPhotos(area, stagingDir.absolutePath))
            .isEqualTo(CommonsAreaPhotoAnswer.Unanswered(PlaceSearchOutage.OFFLINE))
        val saving = createSource(
            allowsNetwork = false,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            conditions = TileNetworkConditions(isOnline = true, isMetered = true, isDataSaverEnabled = true)
        )
        assertThat(saving.areaPhotos(area, stagingDir.absolutePath))
            .isEqualTo(CommonsAreaPhotoAnswer.Unanswered(PlaceSearchOutage.DATA_SAVER))
        assertThat(server.requestCount).isEqualTo(0)

        val online = createSource(allowsNetwork = true, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
        assertThat(
            online.areaPhotos(area, stagingDir.absolutePath)
        ).isEqualTo(CommonsAreaPhotoAnswer.Photos(emptyList()))

        geosearchCode = 503
        assertThat(online.areaPhotos(area, stagingDir.absolutePath))
            .isEqualTo(CommonsAreaPhotoAnswer.Unanswered(PlaceSearchOutage.UNAVAILABLE))

        geosearchCode = 200
        geosearchBody = GEOSEARCH_JSON
        val found = online.areaPhotos(area, stagingDir.absolutePath) as CommonsAreaPhotoAnswer.Photos
        // Commons describes only 9002 here, so only 9002 is offered, staged as a file.
        assertThat(found.photos.map { it.pageId }).containsExactly(9002)
        assertThat(found.photos.all { File(it.localFilePath!!).isFile }).isTrue()

        // Asked to wait, Commons is not asked again until the wait is over.
        geosearchCode = 429
        assertThat(online.areaPhotos(area, stagingDir.absolutePath))
            .isEqualTo(CommonsAreaPhotoAnswer.Unanswered(PlaceSearchOutage.RATE_LIMITED))
        val asked = server.requestCount
        assertThat(online.areaPhotos(area, stagingDir.absolutePath))
            .isEqualTo(CommonsAreaPhotoAnswer.Unanswered(PlaceSearchOutage.RATE_LIMITED))
        assertThat(server.requestCount).isEqualTo(asked)
    }

    @Test
    fun anAreaWhosePhotosCannotBeDescribedOrDownloadedIsNotAnAnswerOfNone() = runTest {
        var info = MockResponse(code = 503)
        var gorge = 503
        var falls = 503
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.target.contains("list=geosearch") -> MockResponse(body = GEOSEARCH_JSON)
                request.target.contains("prop=imageinfo") -> info
                else -> MockResponse.Builder()
                    .code(if (request.target.contains("Gorge.jpg")) gorge else falls)
                    .body(Buffer().write(CommunityTestFixtures.TINY_JPEG_BYTES))
                    .build()
            }
        }
        val area = CommunitySearchArea(center = GeoCoordinate(47.6740, 13.0190), radiusMeters = 2_000.0)
        val staging = File(tempDir, "staging_failures").absolutePath
        val source = createSource(allowsNetwork = true, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
        val unavailable = CommonsAreaPhotoAnswer.Unanswered(PlaceSearchOutage.UNAVAILABLE)

        // Photos are there, but what they are never came.
        assertThat(source.areaPhotos(area, staging)).isEqualTo(unavailable)

        // Described, and no picture arrives.
        info = MockResponse(body = IMAGEINFO_ROUTE_JSON)
        assertThat(source.areaPhotos(area, staging)).isEqualTo(unavailable)

        // One of the two arrives: that is what was found.
        falls = 200
        val partial = source.areaPhotos(area, staging) as CommonsAreaPhotoAnswer.Photos
        assertThat(partial.photos.map { it.pageId }).containsExactly(9002)

        // Asked to wait while the pictures load, the answer says that instead.
        gorge = 429
        falls = 429
        assertThat(source.areaPhotos(area, staging))
            .isEqualTo(CommonsAreaPhotoAnswer.Unanswered(PlaceSearchOutage.RATE_LIMITED))
    }

    @Test
    fun anAreaWhosePhotosMayNotBeShownIsAnAnswerOfNone() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.target.contains("list=geosearch") -> MockResponse(body = GEOSEARCH_JSON)
                else -> MockResponse(body = IMAGEINFO_ROUTE_JSON.replace("CC BY", "CC BY-NC"))
            }
        }
        val area = CommunitySearchArea(center = GeoCoordinate(47.6740, 13.0190), radiusMeters = 2_000.0)

        assertThat(
            createSource(allowsNetwork = true, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
                .areaPhotos(area, File(tempDir, "staging_refused").absolutePath)
        ).isEqualTo(CommonsAreaPhotoAnswer.Photos(emptyList()))
    }

    @Test
    fun aTemporaryFileAKilledProcessLeftAmongThePhotoDescriptionsIsGoneOnceTheyAreRead() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.target.contains("list=geosearch") ->
                    MockResponse.Builder().code(200).body(GEOSEARCH_JSON).build()
                else -> MockResponse.Builder().code(500).build()
            }
        }
        val clock = TestClock(1_780_000_000_000L)
        val source = createSource(
            allowsNetwork = true,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            clock = clock
        )
        val leftover = leftoverTemporaryFile(File(tempDir, "commons_meta"), "page_9001.json", clock)
        val stagingDir = File(tempDir, "staging_leftover").apply { mkdirs() }
        val route = listOf(
            RouteCoordinate(47.6680, 13.0250),
            RouteCoordinate(47.6740, 13.0190),
            RouteCoordinate(47.6810, 13.0120)
        )

        // Commons does not describe the photos, so the route has no answer; the kept descriptions
        // were read first all the same.
        runCatching { source.photosAlongRoute(route, stagingDir.absolutePath) }

        assertThat(leftover.exists()).isFalse()
    }

    @Test
    fun aKeptCaptureTimeIsReadInTheZoneThePhoneIsInWithoutAskingAgain() = runTest {
        val imageInfoCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.target.contains("list=geosearch") -> MockResponse(body = GEOSEARCH_JSON)
                request.target.contains("prop=imageinfo") -> {
                    imageInfoCalls.incrementAndGet()
                    MockResponse(body = IMAGEINFO_ROUTE_JSON)
                }
                else -> MockResponse.Builder()
                    .code(200)
                    .body(Buffer().write(CommunityTestFixtures.TINY_JPEG_BYTES))
                    .build()
            }
        }
        val staging = File(tempDir, "staging_zones").absolutePath
        suspend fun capturedIn(zone: ZoneId): Long =
            createSource(true, UnconfinedTestDispatcher(testScheduler), phoneZone = zone)
                .photosAlongRoute(ROUTE, staging)
                .first { it.pageId == 9001 }
                .capturedAtEpochMillis
        val onTheCamera = LocalDateTime.of(2024, 6, 15, 10, 0)
        val denver = ZoneId.of("America/Denver")
        val tokyo = ZoneId.of("Asia/Tokyo")

        assertThat(capturedIn(denver)).isEqualTo(onTheCamera.atZone(denver).toInstant().toEpochMilli())
        assertThat(capturedIn(denver)).isEqualTo(onTheCamera.atZone(denver).toInstant().toEpochMilli())
        assertThat(imageInfoCalls.get()).isEqualTo(1)

        assertThat(capturedIn(tokyo)).isEqualTo(onTheCamera.atZone(tokyo).toInstant().toEpochMilli())
        assertThat(capturedIn(denver)).isEqualTo(onTheCamera.atZone(denver).toInstant().toEpochMilli())
        assertThat(imageInfoCalls.get()).isEqualTo(1)

        // As an earlier version kept it: the same time read as UTC, and nothing that says so.
        val kept = File(tempDir, "commons_meta/page_9001.json")
        val changedAt = kept.lastModified()
        val fields = Json.parseToJsonElement(kept.readText()).jsonObject
        kept.writeText(JsonObject(fields - setOf("writtenCaptureTime", "format")).toString())
        kept.setLastModified(changedAt)

        assertThat(capturedIn(denver)).isEqualTo(onTheCamera.atZone(denver).toInstant().toEpochMilli())
        assertThat(imageInfoCalls.get()).isEqualTo(2)
        assertThat(capturedIn(denver)).isEqualTo(onTheCamera.atZone(denver).toInstant().toEpochMilli())
        assertThat(imageInfoCalls.get()).isEqualTo(2)
    }

    private fun createSource(
        allowsNetwork: Boolean,
        ioDispatcher: kotlinx.coroutines.CoroutineDispatcher,
        clock: TestClock = TestClock(1_780_000_000_000L),
        conditions: TileNetworkConditions = TileNetworkConditions(isOnline = allowsNetwork),
        phoneZone: ZoneId = ZoneId.of("UTC")
    ): HttpCommonsPhotoSource {
        val mockHost = server.hostName
        val mockPort = server.port
        val redirectingClient = OkHttpClient.Builder()
            .readTimeout(0, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val original = chain.request()
                val redirectedUrl = original.url.newBuilder()
                    .scheme("http")
                    .host(mockHost)
                    .port(mockPort)
                    .build()
                chain.proceed(original.newBuilder().url(redirectedUrl).build())
            }
            .build()
        val policy = object : TileNetworkPolicy {
            override val conditions: StateFlow<TileNetworkConditions> = MutableStateFlow(conditions)
            override val allowsInteractiveRequests: StateFlow<Boolean> = MutableStateFlow(allowsNetwork)
            override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
                TileNetworkPolicyEvaluator.evaluate(purpose, conditions)
        }
        return HttpCommonsPhotoSource(
            wikimedia = WikimediaRequests(redirectingClient, policy, CommonsRequestGate(clock), ioDispatcher),
            clock = clock,
            metaCacheDir = File(tempDir, "commons_meta"),
            ioDispatcher = ioDispatcher,
            phoneZone = { phoneZone }
        )
    }

    private companion object {
        const val EMPTY_GEOSEARCH_JSON = """{ "query": { "geosearch": [] } }"""

        val ROUTE = listOf(
            RouteCoordinate(47.6680, 13.0250),
            RouteCoordinate(47.6740, 13.0190),
            RouteCoordinate(47.6810, 13.0120)
        )

        val REVERSED_ROUTE_PHOTO_IDS = listOf(9002, 9001).map(CommonsTrailPhoto::idForPage)

        val GEOSEARCH_JSON = """
            {
              "query": {
                "geosearch": [
                  { "pageid": 9001, "title": "File:Gorge.jpg", "lat": 47.6740, "lon": 13.0190 },
                  { "pageid": 9002, "title": "File:Falls.jpg", "lat": 47.6805, "lon": 13.0125 }
                ]
              }
            }
        """.trimIndent()

        val GORGE_IMAGEINFO = """
                  {
                    "pageid": 9001,
                    "title": "File:Gorge.jpg",
                    "imageinfo": [
                      {
                        "thumburl": "https://upload.wikimedia.org/wikipedia/commons/thumb/a/a1/Gorge.jpg/960px-Gorge.jpg",
                        "descriptionurl": "https://commons.wikimedia.org/wiki/File:Gorge.jpg",
                        "mime": "image/jpeg",
                        "width": 1600,
                        "height": 1200,
                        "sha1": "abc123",
                        "timestamp": "2024-06-15T10:00:00Z",
                        "extmetadata": {
                          "Artist": { "value": "Clara Berg" },
                          "LicenseShortName": { "value": "CC BY-SA 4.0" },
                          "LicenseUrl": { "value": "https://creativecommons.org/licenses/by-sa/4.0/" },
                          "DateTimeOriginal": { "value": "2024-06-15 10:00:00" }
                        }
                      }
                    ]
                  }
        """.trimIndent()

        val IMAGEINFO_WITH_THUMBERROR_JSON = """
            {
              "query": {
                "pages": [
                  $GORGE_IMAGEINFO,
                  {
                    "pageid": 9002,
                    "title": "File:Falls.jpg",
                    "imageinfo": [
                      {
                        "thumberror": "Error creating thumbnail: temporary failure",
                        "mime": "image/jpeg",
                        "width": 1600,
                        "height": 1200
                      }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()

        val FALLS_IMAGEINFO = """
                  {
                    "pageid": 9002,
                    "title": "File:Falls.jpg",
                    "imageinfo": [
                      {
                        "thumburl": "https://upload.wikimedia.org/wikipedia/commons/thumb/b/b2/Falls.jpg/960px-Falls.jpg",
                        "descriptionurl": "https://commons.wikimedia.org/wiki/File:Falls.jpg",
                        "mime": "image/jpeg",
                        "width": 1600,
                        "height": 1200,
                        "sha1": "def456",
                        "timestamp": "2024-06-15T10:15:00Z",
                        "extmetadata": {
                          "Artist": { "value": "Lukas Weber" },
                          "LicenseShortName": { "value": "CC BY 4.0" },
                          "LicenseUrl": { "value": "https://creativecommons.org/licenses/by/4.0/" },
                          "DateTimeOriginal": { "value": "2024-06-15 10:15:00" }
                        }
                      }
                    ]
                  }
        """.trimIndent()

        val IMAGEINFO_FALLS_VALID_JSON = """{ "query": { "pages": [$FALLS_IMAGEINFO] } }"""
        val IMAGEINFO_ROUTE_JSON = """{ "query": { "pages": [$GORGE_IMAGEINFO, $FALLS_IMAGEINFO] } }"""
    }
}
