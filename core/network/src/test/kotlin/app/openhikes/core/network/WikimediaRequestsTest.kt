package app.openhikes.core.network

import app.openhikes.core.model.CommonsAreaPhotoAnswer
import app.openhikes.core.model.CommonsCopy
import app.openhikes.core.model.CommonsPictureAnswer
import app.openhikes.core.model.CommonsRefetchHold
import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.WikidataFetchResult
import app.openhikes.core.network.WikimediaRequests.Kind
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Duration
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class WikimediaRequestsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun placeArticleRunsWhileCommunityOwnsPermitAndImageInfoFollowsIt() = runTestWithIo { ioDispatcher ->
        val fixture = fixture()
        val hold = fixture.hold(Endpoint.GEOSEARCH)
        val discovery = async { fixture.discover(ioDispatcher) }
        val place = async(start = CoroutineStart.LAZY) { fixture.places().place("Q1") }
        try {
            hold.requested.await()
            place.start()
            runCurrent()
            assertThat(fixture.sent()).containsExactly(Endpoint.GEOSEARCH, Endpoint.ENTITY, Endpoint.ARTICLE).inOrder()
            assertThat(place.isCompleted).isFalse()
        } finally {
            hold.release.complete(Unit)
        }
        assertThat(discovery.await()).isEqualTo(CommonsAreaPhotoAnswer.Photos(emptyList()))
        val card = (place.await() as WikidataFetchResult.Found).place
        assertThat(card?.photo).isNotNull()
        assertThat(fixture.sent().takeLast(2)).containsExactly(Endpoint.PLACE_INFO, Endpoint.IMAGE).inOrder()
        assertThat(fixture.requests.last().header("Accept")).isNull()
    }

    @Test
    fun queuedPlaceAndRepairHonorCommunityRetryAfterUntilItsHttpDate() = runTestWithIo { ioDispatcher ->
        val fixture = fixture()
        val deadline = fixture.clock.now().plusSeconds(6).atZone(ZoneOffset.UTC)
        fixture.rateLimit(Endpoint.GEOSEARCH, DateTimeFormatter.RFC_1123_DATE_TIME.format(deadline))
        val hold = fixture.hold(Endpoint.GEOSEARCH)
        val discovery = async { fixture.discover(ioDispatcher) }
        val place = async(start = CoroutineStart.LAZY) { fixture.places().place("Q1") }
        val repair = async(start = CoroutineStart.LAZY) { fixture.repair() }
        try {
            hold.requested.await()
            place.start()
            repair.start()
            runCurrent()
            assertThat(fixture.sent()).containsExactly(Endpoint.GEOSEARCH, Endpoint.ENTITY, Endpoint.ARTICLE).inOrder()
        } finally {
            hold.release.complete(Unit)
        }
        assertThat(discovery.await()).isEqualTo(CommonsAreaPhotoAnswer.Unanswered(PlaceSearchOutage.RATE_LIMITED))
        val incomplete = place.await() as WikidataFetchResult.Found
        assertThat(incomplete.place?.article?.title).isEqualTo("Falls")
        assertThat(incomplete.place?.isComplete).isFalse()
        assertThat(repair.await()).isEqualTo(CommonsPictureAnswer.Unanswered(CommonsRefetchHold.UNANSWERED))

        fixture.clock.advanceBy(Duration.ofMillis(5_999))
        fixture.retryPhoto(incomplete)
        assertThat(fixture.sent()).containsExactly(Endpoint.GEOSEARCH, Endpoint.ENTITY, Endpoint.ARTICLE).inOrder()
        fixture.clock.advanceBy(Duration.ofMillis(1))

        val complete = fixture.retryPhoto(incomplete) as WikidataFetchResult.Found
        assertThat(complete.place?.isComplete).isTrue()
        assertThat(complete.place?.article).isEqualTo(incomplete.place?.article)
        assertThat(complete.place?.photo).isNotNull()
        assertThat(fixture.sent()).containsExactly(
            Endpoint.GEOSEARCH,
            Endpoint.ENTITY,
            Endpoint.ARTICLE,
            Endpoint.PLACE_INFO,
            Endpoint.IMAGE
        ).inOrder()
    }

    @Test
    fun placeRetryAfterStopsCommunityAndRepairWithoutBlockingWikidataOrWikipedia() = runTest {
        val fixture = fixture()
        fixture.rateLimit(Endpoint.PLACE_INFO, "8")
        val answer = fixture.places().place("Q1") as WikidataFetchResult.Found
        assertThat(answer.place?.isComplete).isFalse()
        assertThat(fixture.discover()).isEqualTo(CommonsAreaPhotoAnswer.Unanswered(PlaceSearchOutage.RATE_LIMITED))
        assertThat(fixture.repair()).isEqualTo(CommonsPictureAnswer.Unanswered(CommonsRefetchHold.UNANSWERED))
        fixture.places().place("Q2")
        assertThat(fixture.sent()).containsExactly(
            Endpoint.ENTITY,
            Endpoint.ARTICLE,
            Endpoint.PLACE_INFO,
            Endpoint.ENTITY,
            Endpoint.ARTICLE
        ).inOrder()

        fixture.clock.advanceBy(Duration.ofSeconds(8))
        assertThat(fixture.discover()).isEqualTo(CommonsAreaPhotoAnswer.Photos(emptyList()))
        assertThat(fixture.repair()).isInstanceOf(CommonsPictureAnswer.Picture::class.java)
        assertThat(fixture.sent().takeLast(3)).containsExactly(Endpoint.GEOSEARCH, Endpoint.REPAIR_INFO, Endpoint.IMAGE)
            .inOrder()
    }

    @Test
    fun repairApiBusyStopsDiscoveryAndLeavesPlaceRetryable() = runTest {
        val fixture = fixture()
        fixture.responses[Endpoint.REPAIR_INFO] = Reply("""{"error":{"code":"maxlag"}}""", retryAfter = "65")
        assertThat(fixture.repair()).isEqualTo(CommonsPictureAnswer.Unanswered(CommonsRefetchHold.UNANSWERED))
        fixture.clock.advanceBy(Duration.ofSeconds(64))
        assertThat(fixture.discover()).isEqualTo(CommonsAreaPhotoAnswer.Unanswered(PlaceSearchOutage.RATE_LIMITED))
        val place = fixture.places().place("Q1") as WikidataFetchResult.Found
        assertThat(place.pendingPhotoFileName).isEqualTo("Falls.jpg")
        assertThat(fixture.sent()).containsExactly(Endpoint.REPAIR_INFO, Endpoint.ENTITY, Endpoint.ARTICLE).inOrder()

        fixture.clock.advanceBy(Duration.ofSeconds(1))
        assertThat((fixture.retryPhoto(place) as WikidataFetchResult.Found).place?.photo).isNotNull()
    }

    @Test
    fun commonsUnavailableWithRetryAfterHoldsOtherRequestsUntilItsDeadline() = runTest {
        val fixture = fixture()
        fixture.responses[Endpoint.PLACE_INFO] = Reply("", code = 503, retryAfter = "12")
        val place = fixture.places().place("Q1") as WikidataFetchResult.Found
        assertThat(place.pendingPhotoFileName).isEqualTo("Falls.jpg")

        fixture.clock.advanceBy(Duration.ofSeconds(11))
        assertThat(fixture.discover()).isEqualTo(CommonsAreaPhotoAnswer.Unanswered(PlaceSearchOutage.RATE_LIMITED))
        assertThat(fixture.sent()).containsExactly(Endpoint.ENTITY, Endpoint.ARTICLE, Endpoint.PLACE_INFO).inOrder()

        fixture.clock.advanceBy(Duration.ofSeconds(1))
        assertThat(fixture.discover()).isEqualTo(CommonsAreaPhotoAnswer.Photos(emptyList()))
    }

    @Test
    fun aClockSetBackDoesNotProlongTheWaitCommonsAskedFor() = runTest {
        val fixture = fixture()
        fixture.responses[Endpoint.PLACE_INFO] = Reply("", code = 503, retryAfter = "12")
        fixture.places().place("Q1")

        fixture.clock.set(fixture.clock.now().minus(Duration.ofHours(2)))
        fixture.clock.advanceBy(Duration.ofSeconds(11))
        assertThat(fixture.discover()).isEqualTo(CommonsAreaPhotoAnswer.Unanswered(PlaceSearchOutage.RATE_LIMITED))
        fixture.clock.advanceBy(Duration.ofSeconds(1))
        assertThat(fixture.discover()).isEqualTo(CommonsAreaPhotoAnswer.Photos(emptyList()))
    }

    @Test
    fun cancellingWaiterNeverSendsItsCommonsRequest() = runTestWithIo { ioDispatcher ->
        val fixture = fixture()
        val hold = fixture.hold(Endpoint.GEOSEARCH)
        val discovery = async { fixture.discover(ioDispatcher) }
        try {
            hold.requested.await()
            val place = async { fixture.places().place("Q1") }
            runCurrent()
            assertThat(fixture.sent()).containsExactly(Endpoint.GEOSEARCH, Endpoint.ENTITY, Endpoint.ARTICLE).inOrder()
            assertThat(place.isCompleted).isFalse()
            place.cancelAndJoin()
        } finally {
            hold.release.complete(Unit)
        }
        discovery.await()
        assertThat(fixture.repair()).isInstanceOf(CommonsPictureAnswer.Picture::class.java)
        assertThat(fixture.sent()).containsExactly(
            Endpoint.GEOSEARCH,
            Endpoint.ENTITY,
            Endpoint.ARTICLE,
            Endpoint.REPAIR_INFO,
            Endpoint.IMAGE
        ).inOrder()
    }

    @Test
    fun dataSaverAfterEntityReplyBlocksSummaryAndImageInfo() = runTest {
        val fixture = fixture()
        fixture.beforeReply = { endpoint -> if (endpoint == Endpoint.ENTITY) fixture.policy.enableDataSaver() }

        assertThat(fixture.places().place("Q1")).isInstanceOf(WikidataFetchResult.Failed::class.java)
        assertThat(fixture.sent()).containsExactly(Endpoint.ENTITY)
    }

    @Test
    fun dataSaverWhilePlaceWaitsForPermitPreservesItsArticle() = runTestWithIo { ioDispatcher ->
        val fixture = fixture()
        val hold = fixture.hold(Endpoint.GEOSEARCH)
        val discovery = async { fixture.discover(ioDispatcher) }
        val place = async(start = CoroutineStart.LAZY) { fixture.places().place("Q1") }
        try {
            hold.requested.await()
            place.start()
            runCurrent()
            assertThat(fixture.sent()).containsExactly(Endpoint.GEOSEARCH, Endpoint.ENTITY, Endpoint.ARTICLE).inOrder()
            fixture.policy.enableDataSaver()
        } finally {
            hold.release.complete(Unit)
        }
        discovery.await()
        val partial = place.await() as WikidataFetchResult.Found
        assertThat(partial.place?.article?.title).isEqualTo("Falls")
        assertThat(partial.place?.isComplete).isFalse()
        assertThat(fixture.sent()).containsExactly(Endpoint.GEOSEARCH, Endpoint.ENTITY, Endpoint.ARTICLE).inOrder()
    }

    @Test
    fun failedArticleCancelsUnusedPhotoWhileItWaitsForThePermit() = runTestWithIo { ioDispatcher ->
        val fixture = fixture()
        fixture.responses[Endpoint.ARTICLE] = Reply("", code = 503)
        val hold = fixture.hold(Endpoint.GEOSEARCH)
        val discovery = async { fixture.discover(ioDispatcher) }
        try {
            hold.requested.await()
            val place = async { fixture.places().place("Q1") }
            runCurrent()
            assertThat(place.isCompleted).isTrue()
            assertThat(place.await()).isEqualTo(WikidataFetchResult.Failed("article_failed"))
        } finally {
            hold.release.complete(Unit)
        }
        discovery.await()
        assertThat(fixture.sent()).containsExactly(Endpoint.GEOSEARCH, Endpoint.ENTITY, Endpoint.ARTICLE).inOrder()
    }

    @Test
    fun dataSaverAfterImageInfoBlocksThumbnailAndLeavesPhotoRetryable() = runTest {
        val fixture = fixture()
        fixture.beforeReply = { endpoint -> if (endpoint == Endpoint.PLACE_INFO) fixture.policy.enableDataSaver() }

        val partial = fixture.places().place("Q1") as WikidataFetchResult.Found
        assertThat(partial.place?.isComplete).isFalse()
        assertThat(partial.pendingPhotoFileName).isEqualTo("Falls.jpg")
        assertThat(fixture.sent()).containsExactly(Endpoint.ENTITY, Endpoint.ARTICLE, Endpoint.PLACE_INFO).inOrder()
    }

    @Test
    fun requestedThumbnailDoesNotHoldCommonsApiPermit() = runTestWithIo { ioDispatcher ->
        val fixture = fixture()
        val hold = fixture.hold(Endpoint.IMAGE)
        val place = async { fixture.places(ioDispatcher).place("Q1") }
        try {
            hold.requested.await()
            assertThat(fixture.discover()).isEqualTo(CommonsAreaPhotoAnswer.Photos(emptyList()))
            assertThat(fixture.sent()).containsAtLeast(Endpoint.IMAGE, Endpoint.GEOSEARCH).inOrder()
        } finally {
            hold.release.complete(Unit)
        }
        assertThat((place.await() as WikidataFetchResult.Found).place?.photo).isNotNull()
    }

    @Test
    fun thumbnailErrorRemainsTemporaryButAnExplicitlyMissingFileCompletesTheCard() = runTest {
        val fixture = fixture()
        fixture.responses[Endpoint.PLACE_INFO] = Reply(
            """{"query":{"pages":[{"pageid":1,"imageinfo":[{"thumberror":"temporary"}]}]}}"""
        )
        val partial = fixture.places().place("Q1") as WikidataFetchResult.Found
        assertThat(partial.place?.isComplete).isFalse()
        assertThat(fixture.sent()).doesNotContain(Endpoint.IMAGE)

        fixture.responses[Endpoint.PLACE_INFO] = Reply("""{"query":{"pages":[{"missing":true}]}}""")
        val complete = fixture.retryPhoto(partial) as WikidataFetchResult.Found
        assertThat(complete.place?.isComplete).isTrue()
        assertThat(complete.place?.photo).isNull()
        assertThat(fixture.sent()).containsExactly(
            Endpoint.ENTITY,
            Endpoint.ARTICLE,
            Endpoint.PLACE_INFO,
            Endpoint.PLACE_INFO
        ).inOrder()
    }

    @Test
    fun anAnswerTooLongIsNoAnswerWhicheverWikimediaServerSentIt() = runTest {
        val fixture = fixture()
        val unanswered = CommonsAreaPhotoAnswer.Unanswered(PlaceSearchOutage.UNAVAILABLE)

        fixture.pad(Endpoint.GEOSEARCH, Kind.COMMONS_API.maxBytes + 1)
        assertThat(fixture.discover()).isEqualTo(unanswered)
        fixture.pad(Endpoint.ENTITY, Kind.OTHER_JSON.maxBytes + 1)
        assertThat(fixture.places().place("Q1")).isInstanceOf(WikidataFetchResult.Failed::class.java)
        fixture.pad(Endpoint.ENTITY, Kind.OTHER_JSON.maxBytes)
        fixture.pad(Endpoint.ARTICLE, Kind.OTHER_JSON.maxBytes + 1)
        assertThat(fixture.places().place("Q1")).isInstanceOf(WikidataFetchResult.Failed::class.java)
        fixture.pad(Endpoint.ARTICLE, Kind.OTHER_JSON.maxBytes)
        fixture.pad(Endpoint.PLACE_INFO, Kind.COMMONS_API.maxBytes + 1)
        val withoutPhoto = fixture.places().place("Q1") as WikidataFetchResult.Found
        assertThat(withoutPhoto.place?.isComplete).isFalse()
        fixture.pad(Endpoint.PLACE_INFO, Kind.COMMONS_API.maxBytes)
        fixture.pad(Endpoint.IMAGE, Kind.COMMONS_IMAGE.maxBytes + 1)
        assertThat(fixture.retryPhoto(withoutPhoto)).isInstanceOf(WikidataFetchResult.Failed::class.java)

        // None of them is taken for a busy server, and each is read at its limit.
        fixture.pad(Endpoint.GEOSEARCH, Kind.COMMONS_API.maxBytes)
        assertThat(fixture.discover()).isEqualTo(CommonsAreaPhotoAnswer.Photos(emptyList()))
        fixture.pad(Endpoint.IMAGE, Kind.COMMONS_IMAGE.maxBytes)
        val photo = (fixture.retryPhoto(withoutPhoto) as WikidataFetchResult.Found).place?.photo
        assertThat(photo?.imageBytes?.size?.toLong()).isEqualTo(Kind.COMMONS_IMAGE.maxBytes)
    }

    private fun runTestWithIo(block: suspend TestScope.(CoroutineDispatcher) -> Unit) =
        StalledHttpServer.withTestIoDispatcher { ioDispatcher -> runTest { block(ioDispatcher) } }

    private fun TestScope.fixture() = Fixture(StandardTestDispatcher(testScheduler), folder.root)

    private class Fixture(private val dispatcher: CoroutineDispatcher, private val directory: File) {
        val clock = TestClock()
        val policy = Policy()
        val requests = CopyOnWriteArrayList<Request>()
        val responses = mutableMapOf(
            Endpoint.GEOSEARCH to Reply("""{"query":{"geosearch":[]}}"""),
            Endpoint.ENTITY to Reply(ENTITY),
            Endpoint.ARTICLE to Reply(ARTICLE),
            Endpoint.PLACE_INFO to Reply(IMAGE_INFO),
            Endpoint.REPAIR_INFO to Reply(IMAGE_INFO),
            Endpoint.IMAGE to Reply("")
        )
        var beforeReply: (Endpoint) -> Unit = {}
        private val gate = CommonsRequestGate(clock)
        private val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests.add(request)
            val endpoint = request.endpoint()
            beforeReply(endpoint)
            responses.getValue(endpoint).response(request, endpoint)
        }.build()
        private val wikimedia = WikimediaRequests(client, policy, gate, dispatcher)

        fun places(ioDispatcher: CoroutineDispatcher = dispatcher) =
            HttpWikidataPlaceSource(requestsOn(ioDispatcher)) { listOf("en-US") }

        suspend fun discover(ioDispatcher: CoroutineDispatcher = dispatcher): CommonsAreaPhotoAnswer =
            HttpCommonsPhotoSource(requestsOn(ioDispatcher), clock, File(directory, "meta"), ioDispatcher)
                .areaPhotos(AREA, directory.path)

        suspend fun repair(): CommonsPictureAnswer = HttpCommonsPhotoRefetch(wikimedia).picture(COPY)

        suspend fun retryPhoto(result: WikidataFetchResult.Found): WikidataFetchResult =
            places().retryPhoto(checkNotNull(result.place), checkNotNull(result.pendingPhotoFileName))

        fun sent(): List<Endpoint> = requests.map { it.endpoint() }

        fun rateLimit(endpoint: Endpoint, retryAfter: String) {
            responses[endpoint] = Reply("", code = 429, retryAfter = retryAfter)
        }

        /** Spaces after the usual answer, to [length] bytes. */
        fun pad(endpoint: Endpoint, length: Long) {
            responses[endpoint] = responses.getValue(endpoint).copy(paddedLength = length)
        }

        fun hold(endpoint: Endpoint) = HeldReply().also { hold ->
            beforeReply = { requested ->
                if (requested == endpoint) {
                    hold.requested.complete(Unit)
                    runBlocking { hold.release.await() }
                }
            }
        }

        private fun requestsOn(ioDispatcher: CoroutineDispatcher): WikimediaRequests =
            if (ioDispatcher == dispatcher) wikimedia else WikimediaRequests(client, policy, gate, ioDispatcher)
    }

    private class Policy : TileNetworkPolicy {
        override val conditions = MutableStateFlow(TileNetworkConditions(isMetered = true))
        override val allowsInteractiveRequests = MutableStateFlow(true)

        override fun decide(purpose: TileNetworkPurpose) =
            TileNetworkPolicyEvaluator.evaluate(purpose, conditions.value)

        fun enableDataSaver() {
            conditions.value = conditions.value.copy(isDataSaverEnabled = true)
            allowsInteractiveRequests.value = false
        }
    }

    private class HeldReply {
        val requested = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
    }

    private data class Reply(
        val text: String,
        val code: Int = 200,
        val retryAfter: String? = null,
        val paddedLength: Long = 0
    ) {
        fun response(request: Request, endpoint: Endpoint): Response = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("Test response")
            .body(
                body(
                    if (endpoint ==
                        Endpoint.IMAGE
                    ) {
                        CommunityTestFixtures.TINY_JPEG_BYTES
                    } else {
                        text.encodeToByteArray()
                    }
                )
            )
            .apply { retryAfter?.let { header("Retry-After", it) } }
            .build()

        private fun body(content: ByteArray): ResponseBody {
            val padded = content.copyOf(maxOf(content.size, paddedLength.toInt()))
            padded.fill(' '.code.toByte(), fromIndex = content.size)
            return padded.toResponseBody()
        }
    }

    private enum class Endpoint { ENTITY, ARTICLE, GEOSEARCH, PLACE_INFO, REPAIR_INFO, IMAGE }

    private companion object {
        val AREA = CommunitySearchArea(GeoCoordinate(47.6740, 13.0190), radiusMeters = 2_000.0)
        val COPY = CommonsCopy("Repair.jpg", "abc123", "Clara Berg", "CC BY-SA 4.0")

        fun Request.endpoint(): Endpoint = when {
            url.host == "www.wikidata.org" -> Endpoint.ENTITY
            url.host.endsWith(".wikipedia.org") -> Endpoint.ARTICLE
            url.host == "upload.wikimedia.org" -> Endpoint.IMAGE
            url.queryParameter("list") == "geosearch" -> Endpoint.GEOSEARCH
            url.queryParameter("titles") == "File:Falls.jpg" -> Endpoint.PLACE_INFO
            url.queryParameter("titles") == "File:Repair.jpg" -> Endpoint.REPAIR_INFO
            else -> error("Unexpected Wikimedia request $url")
        }

        const val ENTITY = """
            {"entities":{"Q1":{
              "sitelinks":{"enwiki":{"title":"Falls"}},
              "claims":{"P18":[{"rank":"normal","mainsnak":{"datavalue":{"value":"Falls.jpg"}}}]}
            }}}
        """
        const val ARTICLE = """
            {"type":"standard","title":"Falls","extract":"A waterfall near the trail.",
             "content_urls":{"desktop":{"page":"https://en.wikipedia.org/wiki/Falls"}}}
        """
        const val IMAGE_INFO = """
            {"query":{"pages":[{"pageid":1,"imageinfo":[{
              "thumburl":"https://upload.wikimedia.org/wikipedia/commons/thumb/Falls.jpg",
              "descriptionurl":"https://commons.wikimedia.org/wiki/File:Falls.jpg",
              "mime":"image/jpeg","width":1000,"sha1":"abc123",
              "extmetadata":{"LicenseShortName":{"value":"CC BY-SA 4.0"},"Artist":{"value":"Clara Berg"}}
            }]}]}}
        """
    }
}
