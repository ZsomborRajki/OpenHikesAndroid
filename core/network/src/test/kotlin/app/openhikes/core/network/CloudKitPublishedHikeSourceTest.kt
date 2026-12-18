package app.openhikes.core.network

import app.openhikes.core.model.CommunityCloudConfig
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.ContributedPhotosAnswer
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.PublishedHikeAnswer
import app.openhikes.core.model.PublishedHikeOutage
import app.openhikes.core.model.PublishedListingsAnswer
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class CloudKitPublishedHikeSourceTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var elsewhere: MockWebServer
    private val clock = TestClock()
    private val area = CommunitySearchArea(center = GeoCoordinate(47.674_412, 13.019_877), radiusMeters = 12_345.6)

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        elsewhere = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        server.close()
        elsewhere.close()
    }

    @Test
    fun asksForTheNearestReviewedListingsWithTheReadOnlyTokenAlone() = runTest {
        server.enqueue(json(queryAnswer(listingRecord("hike-1", "Sunrise", authorId = "_anna"))))
        server.enqueue(json(lookupAnswer(submissionRecord("submission-hike-1", outline = GOOGLE_EXAMPLE_POLYLINE))))

        val answer = source().listings(area, limit = 25, hiddenAuthorIds = emptySet())

        val listings = (answer as PublishedListingsAnswer.Listings).listings
        assertThat(listings.map { it.id }).containsExactly("hike-1")
        val listing = listings.single()
        assertThat(listing.isPublished).isTrue()
        assertThat(listing.publication?.authorName).isEqualTo("Anna")
        assertThat(listing.publication?.submissionId).isEqualTo("submission-hike-1")
        assertThat(listing.publication?.photoCount).isEqualTo(2)
        assertThat(listing.route).hasSize(3)

        val query = server.takeRequest()
        assertThat(query.method).isEqualTo("POST")
        assertThat(query.url.encodedPath)
            .isEqualTo("/database/1/iCloud.tappium.com.OpenHikes/production/public/records/query")
        assertThat(query.url.queryParameterNames).containsExactly("ckAPIToken")
        assertThat(query.url.queryParameter("ckAPIToken")).isEqualTo(TOKEN)
        val body = query.jsonBody()
        assertThat(body["resultsLimit"]!!.jsonPrimitive.content).isEqualTo("25")
        val queryPart = body["query"]!!.jsonObject
        assertThat(queryPart["recordType"]!!.jsonPrimitive.content).isEqualTo("CommunityHike")
        val filter = queryPart["filterBy"]!!.jsonArray.single().jsonObject
        assertThat(filter["comparator"]!!.jsonPrimitive.content).isEqualTo("NEAR")
        assertThat(filter["fieldName"]!!.jsonPrimitive.content).isEqualTo("location")
        assertThat(filter["distance"]!!.jsonPrimitive.content).isEqualTo("12346")
        val center = filter["fieldValue"]!!.jsonObject
        assertThat(center["type"]!!.jsonPrimitive.content).isEqualTo("LOCATION")
        // The center goes out rounded to about 100 m, never the camera's exact position.
        assertThat(center["value"]!!.jsonObject["latitude"]!!.jsonPrimitive.content).isEqualTo("47.674")
        assertThat(center["value"]!!.jsonObject["longitude"]!!.jsonPrimitive.content).isEqualTo("13.02")
        val sort = queryPart["sortBy"]!!.jsonArray.single().jsonObject
        assertThat(sort["relativeLocation"]).isEqualTo(center)
        assertThat(sort["ascending"]!!.jsonPrimitive.content).isEqualTo("true")

        val lookup = server.takeRequest()
        assertThat(lookup.url.encodedPath).endsWith("/public/records/lookup")
        val lookupBody = lookup.jsonBody()
        assertThat(lookupBody["records"]!!.jsonArray.map { it.jsonObject["recordName"]!!.jsonPrimitive.content })
            .containsExactly("submission-hike-1")
        assertThat(
            lookupBody["desiredKeys"]!!.jsonArray.map {
                it.jsonPrimitive.content
            }
        ).containsExactly("routeOutline")
    }

    @Test
    fun showsOnlyListingsAPersonPublishedExactlyAsTheIosAppReadsThem() = runTest {
        server.enqueue(
            json(
                queryAnswer(
                    listingRecord("kept", "Kept", authorId = "  _kept  "),
                    listingRecord("no-author", "No author", authorId = "   "),
                    listingRecord("no-submission", "No submission", authorId = "_a", submission = null),
                    listingRecord("no-title", null, authorId = "_a"),
                    listingRecord("no-location", "No location", authorId = "_a", location = null),
                    listingRecord("osm:r/4811001", "Looks curated", authorId = "_a"),
                    listingRecord(
                        "a-submission",
                        "Wrong type",
                        authorId = "_a",
                        recordType = "CommunityHikeSubmission"
                    ),
                    """{"recordName":"broken","serverErrorCode":"NOT_FOUND"}"""
                )
            )
        )
        server.enqueue(json(lookupAnswer()))

        val answer = source().listings(area, limit = 25, hiddenAuthorIds = emptySet())

        val listings = (answer as PublishedListingsAnswer.Listings).listings
        assertThat(listings.map { it.id }).containsExactly("kept")
        assertThat(listings.single().publication?.authorId).isEqualTo("_kept")
    }

    @Test
    fun blockedHikersCostNoRowAndTheNextPageIsAskedForWithItsMarker() = runTest {
        server.enqueue(
            json(
                queryAnswer(
                    listingRecord("blocked-1", "B1", authorId = "_blocked"),
                    listingRecord("kept-1", "K1", authorId = "_kept"),
                    marker = "page-two"
                )
            )
        )
        server.enqueue(json(queryAnswer(listingRecord("kept-2", "K2", authorId = "_kept"))))
        server.enqueue(json(lookupAnswer()))

        val answer = source().listings(area, limit = 2, hiddenAuthorIds = setOf("_blocked"))

        assertThat((answer as PublishedListingsAnswer.Listings).listings.map { it.id })
            .containsExactly("kept-1", "kept-2")
            .inOrder()
        assertThat(server.takeRequest().jsonBody()["continuationMarker"]).isNull()
        assertThat(server.takeRequest().jsonBody()["continuationMarker"]!!.jsonPrimitive.content).isEqualTo("page-two")
    }

    @Test
    fun neverAsksMoreThanFourPagesForOneList() = runTest {
        repeat(5) { page ->
            server.enqueue(
                json(queryAnswer(listingRecord("blocked-$page", "B", authorId = "_blocked"), marker = "m$page"))
            )
        }

        val answer = source().listings(area, limit = 5, hiddenAuthorIds = setOf("_blocked"))

        assertThat((answer as PublishedListingsAnswer.Listings).listings).isEmpty()
        assertThat(server.requestCount).isEqualTo(4)
    }

    @Test
    fun offlineOrUnderDataSaverAsksNothing() = runTest {
        val offline = source(TileNetworkConditions(isOnline = false))
        assertThat(offline.listings(area, 25, emptySet()))
            .isEqualTo(PublishedListingsAnswer.Failed(PublishedHikeOutage.OFFLINE))

        val saver = source(TileNetworkConditions(isOnline = true, isMetered = true, isDataSaverEnabled = true))
        assertThat(saver.listings(area, 25, emptySet()))
            .isEqualTo(PublishedListingsAnswer.Failed(PublishedHikeOutage.OFFLINE))
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun aThrottledAnswerHoldsEveryRequestBackForTheWaitItAskedFor() = runTest {
        server.enqueue(MockResponse(code = 503, body = """{"serverErrorCode":"THROTTLED","retryAfter":30}"""))
        val source = source()

        assertThat(source.listings(area, 25, emptySet()))
            .isEqualTo(PublishedListingsAnswer.Failed(PublishedHikeOutage.THROTTLED))
        assertThat(source.listings(area, 25, emptySet()))
            .isEqualTo(PublishedListingsAnswer.Failed(PublishedHikeOutage.THROTTLED))
        assertThat(server.requestCount).isEqualTo(1)

        clock.advanceBy(Duration.ofSeconds(31))
        server.enqueue(json(queryAnswer()))
        assertThat(source.listings(area, 25, emptySet())).isEqualTo(PublishedListingsAnswer.Listings(emptyList()))
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun aTooManyRequestsAnswerIsThrottledToo() = runTest {
        server.enqueue(MockResponse.Builder().code(429).addHeader("Retry-After", "5").body("{}").build())

        assertThat(source().listings(area, 25, emptySet()))
            .isEqualTo(PublishedListingsAnswer.Failed(PublishedHikeOutage.THROTTLED))
    }

    @Test
    fun anAnswerAskingForASignInIsRefusedAndItsAddressNeverOpened() = runTest {
        val signIn = elsewhere.url("/signin").toString()
        server.enqueue(
            MockResponse(
                code = 421,
                body = """{"serverErrorCode":"AUTHENTICATION_REQUIRED","redirectURL":"$signIn","reason":"sign in"}"""
            )
        )
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", signIn).build())
        server.enqueue(MockResponse(code = 401, body = """{"serverErrorCode":"AUTHENTICATION_FAILED"}"""))
        server.enqueue(MockResponse(code = 403, body = """{"serverErrorCode":"ACCESS_DENIED"}"""))
        val source = source()

        assertThat(source.listings(area, 25, emptySet()))
            .isEqualTo(PublishedListingsAnswer.Failed(PublishedHikeOutage.REFUSED))
        assertThat(source.listings(area, 25, emptySet()))
            .isEqualTo(PublishedListingsAnswer.Failed(PublishedHikeOutage.UNAVAILABLE))
        assertThat(source.listings(area, 25, emptySet()))
            .isEqualTo(PublishedListingsAnswer.Failed(PublishedHikeOutage.REFUSED))
        assertThat(source.listings(area, 25, emptySet()))
            .isEqualTo(PublishedListingsAnswer.Failed(PublishedHikeOutage.REFUSED))
        assertThat(elsewhere.requestCount).isEqualTo(0)
        repeat(4) { assertThat(server.takeRequest().url.queryParameter("ckWebAuthToken")).isNull() }
    }

    @Test
    fun aBuildWithoutATokenOrReportAddressIsNotConfigured() {
        assertThat(plainSource(CommunityCloudConfig.NONE).isConfigured).isFalse()
        assertThat(plainSource(CommunityCloudConfig(apiToken = TOKEN)).isConfigured).isFalse()
        assertThat(
            plainSource(CommunityCloudConfig(apiToken = TOKEN, reportAddress = "reports@example.org")).isConfigured
        )
            .isTrue()
    }

    @Test
    fun opensAHikeWithItsRoutePhotosAndPinsFromTheRecordsAsTheyAreNow() = runTest {
        server.enqueue(
            json(
                lookupAnswer(
                    listingRecord("hike-1", "Sunrise", authorId = "_anna"),
                    submissionRecord(
                        "submission-hike-1",
                        notes = "Left at four.",
                        route = asset("/assets/route/\${f}"),
                        photos = listOf(asset("/assets/photo-0"), asset("/assets/photo-1")),
                        pins = asset("/assets/pins")
                    )
                )
            )
        )
        server.enqueue(MockResponse(code = 200, body = ROUTE_JSON))
        server.enqueue(
            MockResponse(
                code = 200,
                body = """[{"capturedAt":741484800,"latitude":47.61,"longitude":13.01},{"capturedAt":741485400}]"""
            )
        )
        server.enqueue(MockResponse(code = 200, body = "photo-zero"))
        server.enqueue(MockResponse(code = 200, body = "photo-one"))
        val dir = temporaryFolder.newFolder()

        val answer = source().hike(published("hike-1"), dir.absolutePath)

        val contents = (answer as PublishedHikeAnswer.Loaded).contents
        assertThat(contents.notes).isEqualTo("Left at four.")
        assertThat(contents.route).hasSize(3)
        assertThat(contents.route[2].boundary).isEqualTo(RouteBoundary.PAUSED)
        assertThat(contents.photos).hasSize(2)
        val (first, second) = contents.photos
        assertThat(File(first.localFilePath!!).readText()).isEqualTo("photo-zero")
        assertThat(File(second.localFilePath!!).readText()).isEqualTo("photo-one")
        assertThat(first.mapCoordinate).isEqualTo(GeoCoordinate(47.61, 13.01))
        assertThat(second.mapCoordinate).isNull()
        assertThat(first.credit.author).isEqualTo("Anna")
        assertThat(first.toHikePhotoLicense()).isNull()
        assertThat(first.sharedBy?.contributionId).isNull()

        val lookup = server.takeRequest().jsonBody()
        assertThat(lookup["records"]!!.jsonArray.map { it.jsonObject["recordName"]!!.jsonPrimitive.content })
            .containsExactly("hike-1", "submission-hike-1")
        // The file name placeholder CloudKit leaves in a download address is filled in.
        assertThat(server.takeRequest().url.encodedPath).isEqualTo("/assets/route/asset")
    }

    @Test
    fun aHikeTakenDownSinceTheListIsGone() = runTest {
        server.enqueue(
            json(
                lookupAnswer(
                    """{"recordName":"hike-1","serverErrorCode":"NOT_FOUND","reason":"Record not found"}""",
                    submissionRecord("submission-hike-1", route = asset("/assets/route"))
                )
            )
        )
        // Republished on another submission since the list was fetched: what was listed is gone.
        server.enqueue(
            json(
                lookupAnswer(
                    listingRecord("hike-1", "Sunrise", authorId = "_anna", submission = "submission-other"),
                    submissionRecord("submission-hike-1", route = asset("/assets/route"))
                )
            )
        )
        // Unpublished: the listing no longer passes the published filter.
        server.enqueue(
            json(
                lookupAnswer(
                    listingRecord("hike-1", "Sunrise", authorId = ""),
                    submissionRecord("submission-hike-1", route = asset("/assets/route"))
                )
            )
        )
        val source = source()
        val dir = temporaryFolder.newFolder().absolutePath

        repeat(3) { assertThat(source.hike(published("hike-1"), dir)).isEqualTo(PublishedHikeAnswer.Gone) }
        assertThat(server.requestCount).isEqualTo(3)
    }

    @Test
    fun aRouteThatIsMissingOrUnreadableIsGoneAndOneThatCannotBeFetchedFails() = runTest {
        val dir = temporaryFolder.newFolder().absolutePath
        val source = source()
        val records = lookupAnswer(
            listingRecord("hike-1", "Sunrise", authorId = "_anna"),
            submissionRecord("submission-hike-1", route = asset("/assets/route"))
        )

        server.enqueue(json(records))
        server.enqueue(MockResponse(code = 404))
        assertThat(source.hike(published("hike-1"), dir)).isEqualTo(PublishedHikeAnswer.Gone)

        server.enqueue(json(records))
        server.enqueue(MockResponse(code = 200, body = "not a route"))
        assertThat(source.hike(published("hike-1"), dir)).isEqualTo(PublishedHikeAnswer.Gone)

        server.enqueue(json(records))
        server.enqueue(MockResponse(code = 500))
        assertThat(source.hike(published("hike-1"), dir))
            .isEqualTo(PublishedHikeAnswer.Failed(PublishedHikeOutage.UNAVAILABLE))
    }

    @Test
    fun aPhotoThatDoesNotDownloadKeepsItsPlaceWithoutAFile() = runTest {
        server.enqueue(
            json(
                lookupAnswer(
                    listingRecord("hike-1", "Sunrise", authorId = "_anna"),
                    submissionRecord(
                        "submission-hike-1",
                        route = asset("/assets/route"),
                        photos = listOf(asset("/assets/photo-0"), asset("/assets/photo-1"))
                    )
                )
            )
        )
        server.enqueue(MockResponse(code = 200, body = ROUTE_JSON))
        server.enqueue(MockResponse(code = 500))
        server.enqueue(MockResponse(code = 200, body = "photo-one"))

        val answer = source().hike(published("hike-1"), temporaryFolder.newFolder().absolutePath)

        val photos = (answer as PublishedHikeAnswer.Loaded).contents.photos
        assertThat(photos.map { it.localFilePath != null }).containsExactly(false, true).inOrder()
        // Without pins, a hike's photos stand at its trailhead and are not put on the map.
        assertThat(photos.map { it.mapCoordinate }).containsExactly(null, null)
    }

    @Test
    fun filesAreOnlyEverDownloadedFromTheAllowedHosts() = runTest {
        server.enqueue(
            json(
                lookupAnswer(
                    listingRecord("hike-1", "Sunrise", authorId = "_anna"),
                    submissionRecord("submission-hike-1", route = elsewhere.url("/route").toString().asAssetJson())
                )
            )
        )
        val source = source(assetHosts = { url -> url.port == server.port })

        assertThat(source.hike(published("hike-1"), temporaryFolder.newFolder().absolutePath))
            .isEqualTo(PublishedHikeAnswer.Gone)
        assertThat(elsewhere.requestCount).isEqualTo(0)
    }

    @Test
    fun appleHostsAloneAndOnlyOverHttpsAreAllowedByDefault() {
        val apple = CloudKitAssetHosts.APPLE
        assertThat(apple.allows("https://cvws.icloud-content.com/B/abc/\$%7Bf%7D".toHttpUrl())).isTrue()
        assertThat(apple.allows("https://api.apple-cloudkit.com/x".toHttpUrl())).isTrue()
        assertThat(apple.allows("http://cvws.icloud-content.com/B/abc".toHttpUrl())).isFalse()
        assertThat(apple.allows("https://icloud-content.com.example.org/B".toHttpUrl())).isFalse()
        assertThat(apple.allows("https://example.org/B".toHttpUrl())).isFalse()
    }

    @Test
    fun photosOtherHikersAddedComeInPublishedOrderLeavingOutBlockedHikers() = runTest {
        server.enqueue(
            json(
                queryAnswer(
                    contributionRecord(
                        "contribution-1",
                        "photos-1",
                        authorId = "_mia",
                        authorName = "Mia",
                        photoCount = 1
                    ),
                    contributionRecord(
                        "contribution-2",
                        "photos-2",
                        authorId = "_blocked",
                        authorName = "B",
                        photoCount = 1
                    ),
                    contributionRecord("contribution-3", null, authorId = "_lee", authorName = "Lee", photoCount = 1)
                )
            )
        )
        server.enqueue(
            json(
                lookupAnswer(
                    photoSubmissionRecord("photos-1", asset("/assets/added-0"))
                )
            )
        )
        server.enqueue(MockResponse(code = 200, body = "added"))

        val answer = source().contributedPhotos(
            listingId = "osm:r/4811001",
            hiddenAuthorIds = setOf("_blocked"),
            stagingDirectoryPath = temporaryFolder.newFolder().absolutePath
        )

        val photos = (answer as ContributedPhotosAnswer.Photos).photos
        assertThat(photos).hasSize(1)
        val photo = photos.single()
        assertThat(photo.sharedBy?.contributionId).isEqualTo("contribution-1")
        assertThat(photo.sharedBy?.authorId).isEqualTo("_mia")
        assertThat(photo.sharedBy?.listingId).isEqualTo("osm:r/4811001")
        assertThat(photo.mapCoordinate).isNull()

        val query = server.takeRequest().jsonBody()["query"]!!.jsonObject
        assertThat(query["recordType"]!!.jsonPrimitive.content).isEqualTo("CommunityPhotoContribution")
        val filter = query["filterBy"]!!.jsonArray.single().jsonObject
        assertThat(filter["comparator"]!!.jsonPrimitive.content).isEqualTo("EQUALS")
        assertThat(filter["fieldValue"]!!.jsonObject["value"]!!.jsonPrimitive.content).isEqualTo("osm:r/4811001")
        assertThat(query["sortBy"]!!.jsonArray.single().jsonObject["fieldName"]!!.jsonPrimitive.content)
            .isEqualTo("publishedAt")
    }

    @Test
    fun aSetOfAddedPhotosNoneOfWhichArrivedIsNotShown() = runTest {
        server.enqueue(json(queryAnswer(contributionRecord("c-1", "photos-1", "_mia", "Mia", photoCount = 1))))
        server.enqueue(
            json(
                lookupAnswer(
                    photoSubmissionRecord("photos-1", asset("/assets/added-0"))
                )
            )
        )
        server.enqueue(MockResponse(code = 500))

        val answer = source().contributedPhotos("hike-1", emptySet(), temporaryFolder.newFolder().absolutePath)

        assertThat(answer).isEqualTo(ContributedPhotosAnswer.Photos(emptyList()))
    }

    @Test
    fun keepsAddedPhotosWithinTheTrailsPhotoBudget() {
        val sets = (1..4).map { index ->
            PublishedContribution("c$index", "p$index", "_a$index", "", null, photoCount = 25)
        }

        assertThat(PublishedRecordReader.withinPhotoBudget(sets, maximumPhotos = 60).map { it.id })
            .containsExactly("c1", "c2")
            .inOrder()
        // The first set is always taken, however many photos it has.
        assertThat(
            PublishedRecordReader.withinPhotoBudget(
                listOf(PublishedContribution("big", "p", "_a", "", null, photoCount = 90)),
                maximumPhotos = 60
            )
        ).hasSize(1)
    }

    private fun TestScope.source(
        conditions: TileNetworkConditions = TileNetworkConditions(isOnline = true),
        config: CommunityCloudConfig = CommunityCloudConfig(apiToken = TOKEN, reportAddress = "reports@example.org"),
        assetHosts: CloudKitAssetHosts = CloudKitAssetHosts { true }
    ) = CloudKitPublishedHikeSource(
        httpClient = OkHttpClient.Builder().retryOnConnectionFailure(false).build(),
        tileNetworkPolicy = FixedPolicy(conditions),
        config = config,
        baseUrl = server.url("/").toString(),
        assetHosts = assetHosts,
        clock = clock,
        ioDispatcher = UnconfinedTestDispatcher(testScheduler)
    )

    private fun plainSource(config: CommunityCloudConfig) = CloudKitPublishedHikeSource(
        httpClient = OkHttpClient(),
        tileNetworkPolicy = FixedPolicy(TileNetworkConditions()),
        config = config,
        baseUrl = server.url("/").toString(),
        assetHosts = CloudKitAssetHosts.APPLE,
        clock = clock,
        ioDispatcher = UnconfinedTestDispatcher()
    )

    private fun published(id: String): CommunityListing = PublishedRecordReader.listing(
        CloudKitRecord.from(Json.parseToJsonElement(listingRecord(id, "Sunrise", authorId = "_anna")))!!
    )!!

    private fun asset(path: String): String = server.url(path).toString().replace("%7Bf%7D", "{f}").asAssetJson()

    private fun String.asAssetJson(): String = """{"downloadURL":"$this","size":100}"""

    private fun json(body: String) = MockResponse(code = 200, body = body)

    private fun queryAnswer(vararg records: String, marker: String? = null): String =
        """{"records":[${records.joinToString(",")}]${marker?.let { ",\"continuationMarker\":\"$it\"" }.orEmpty()}}"""

    private fun lookupAnswer(vararg records: String): String = """{"records":[${records.joinToString(",")}]}"""

    @Suppress("LongParameterList")
    private fun listingRecord(
        name: String,
        title: String?,
        authorId: String,
        submission: String? = "submission-$name",
        location: Pair<Double, Double>? = 47.67 to 13.02,
        recordType: String = "CommunityHike"
    ): String {
        val fields = buildList {
            submission?.let {
                add(""""submission":{"type":"REFERENCE","value":{"recordName":"$it","action":"NONE"}}""")
            }
            title?.let { add(""""title":{"type":"STRING","value":"$it"}""") }
            location?.let {
                add(""""location":{"type":"LOCATION","value":{"latitude":${it.first},"longitude":${it.second}}}""")
            }
            add(""""authorID":{"type":"STRING","value":"$authorId"}""")
            add(""""authorName":{"type":"STRING","value":"Anna"}""")
            add(""""distanceMeters":{"type":"DOUBLE","value":5230.5}""")
            add(""""photoCount":{"type":"INT64","value":2}""")
            add(""""hikeDate":{"type":"TIMESTAMP","value":1719792000000}""")
            add(""""publishedAt":{"type":"TIMESTAMP","value":1720396800000}""")
        }
        return """{"recordName":"$name","recordType":"$recordType","fields":{${fields.joinToString(",")}}}"""
    }

    private fun submissionRecord(
        name: String,
        outline: String? = null,
        notes: String? = null,
        route: String? = null,
        photos: List<String> = emptyList(),
        pins: String? = null
    ): String {
        val fields = buildList {
            outline?.let { add(""""routeOutline":{"type":"STRING","value":"${it.replace("\\", "\\\\")}"}""") }
            notes?.let { add(""""trackDescription":{"type":"STRING","value":"$it"}""") }
            route?.let { add(""""route":{"type":"ASSETID","value":$it}""") }
            if (photos.isNotEmpty()) add(""""photos":{"type":"ASSETID_LIST","value":[${photos.joinToString(",")}]}""")
            pins?.let { add(""""photoPins":{"type":"ASSETID","value":$it}""") }
        }
        return """{"recordName":"$name","recordType":"CommunityHikeSubmission","fields":{${fields.joinToString(
            ","
        )}}}"""
    }

    private fun contributionRecord(
        name: String,
        photos: String?,
        authorId: String,
        authorName: String,
        photoCount: Int
    ): String {
        val fields = buildList {
            add(""""listing":{"type":"STRING","value":"listing"}""")
            photos?.let {
                add(""""photoSubmission":{"type":"REFERENCE","value":{"recordName":"$it","action":"NONE"}}""")
            }
            add(""""authorID":{"type":"STRING","value":"$authorId"}""")
            add(""""authorName":{"type":"STRING","value":"$authorName"}""")
            add(""""photoCount":{"type":"INT64","value":$photoCount}""")
            add(""""publishedAt":{"type":"TIMESTAMP","value":1720396800000}""")
        }
        return """{"recordName":"$name","recordType":"CommunityPhotoContribution","fields":{${fields.joinToString(
            ","
        )}}}"""
    }

    private fun photoSubmissionRecord(name: String, vararg photos: String): String =
        """{"recordName":"$name","recordType":"CommunityPhotoSubmission",""" +
            """"fields":{"photos":{"type":"ASSETID_LIST","value":[${photos.joinToString(",")}]}}}"""

    private fun RecordedRequest.jsonBody(): JsonObject =
        Json.parseToJsonElement(requireNotNull(body).utf8()) as JsonObject

    private class FixedPolicy(private val current: TileNetworkConditions) : TileNetworkPolicy {
        override val conditions: StateFlow<TileNetworkConditions> = MutableStateFlow(current)
        override val allowsInteractiveRequests: StateFlow<Boolean> =
            MutableStateFlow(decide(TileNetworkPurpose.INTERACTIVE).isAllowed)

        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, current)
    }

    private companion object {
        const val TOKEN = "read-only-test-token"

        /** Google's documented example: (38.5, -120.2), (40.7, -120.95), (43.252, -126.453). */
        const val GOOGLE_EXAMPLE_POLYLINE = "_p~iF~ps|U_ulLnnqC_mqNvxq`@"

        const val ROUTE_JSON = """{"route":[{"latitude":47.60,"longitude":13.00,"elevation":800},""" +
            """{"latitude":47.61,"longitude":13.01,"elevation":850},""" +
            """{"latitude":47.62,"longitude":13.02,"elevation":900,"boundary":"paused"}]}"""
    }
}
