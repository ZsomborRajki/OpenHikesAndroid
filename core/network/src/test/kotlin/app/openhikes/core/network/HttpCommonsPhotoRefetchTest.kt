package app.openhikes.core.network

import app.openhikes.core.model.CommonsCopy
import app.openhikes.core.model.CommonsPictureAnswer
import app.openhikes.core.model.CommonsRefetchHold
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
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
class HttpCommonsPhotoRefetchTest {
    private lateinit var server: MockWebServer
    private val requests = CopyOnWriteArrayList<String>()
    private var conditions = TileNetworkConditions()
    private var imageInfoCode = 200
    private var imageInfoBody = fileJson(sha1 = "abc123")
    private var revisionsBody = REVISIONS_JSON
    private var thumbnailBytes: ByteArray = CommunityTestFixtures.TINY_JPEG_BYTES
    private var redirectedThumbnailCode = 200

    private val copy = CommonsCopy(
        fileTitle = "Falls.jpg",
        fileSha1 = "abc123",
        author = "Clara Berg",
        licenseName = "CC BY-SA 4.0"
    )

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val target = request.target
                requests += target
                return when {
                    target.contains("iiprop=url%7Csha1&") ->
                        MockResponse.Builder().code(200).body(revisionsBody).build()
                    target.contains("prop=imageinfo") ->
                        MockResponse.Builder().code(imageInfoCode).body(imageInfoBody).build()
                    target.contains("/redirect/") ->
                        MockResponse.Builder()
                            .code(302)
                            .addHeader("Location", server.url("/thumb/elsewhere.jpg"))
                            .build()
                    target == "/thumb/elsewhere.jpg" -> MockResponse.Builder().code(redirectedThumbnailCode)
                        .addHeader("Retry-After", "900")
                        .body(Buffer().write(thumbnailBytes)).build()
                    target.contains("/thumb/") ->
                        MockResponse.Builder().code(200).body(Buffer().write(thumbnailBytes)).build()
                    else -> MockResponse.Builder().code(404).build()
                }
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun downloadsTheCurrentRevisionByTheFileNameTheCopyKeeps() = runTest {
        val answer = refetch().picture(copy)

        assertThat(answer).isInstanceOf(CommonsPictureAnswer.Picture::class.java)
        assertThat((answer as CommonsPictureAnswer.Picture).bytes).isEqualTo(CommunityTestFixtures.TINY_JPEG_BYTES)
        assertThat(requests.first()).contains("titles=File%3AFalls.jpg")
        assertThat(requests.last()).contains("/960px-Falls.jpg")
    }

    @Test
    fun downloadsTheEarlierRevisionAFileOverwrittenSinceWasSavedFrom() = runTest {
        imageInfoBody = fileJson(sha1 = "newer999")

        val answer = refetch().picture(copy)

        assertThat(answer).isInstanceOf(CommonsPictureAnswer.Picture::class.java)
        assertThat(requests).hasSize(3)
        assertThat(requests.last()).contains("/archive/")
    }

    @Test
    fun refusesWhenTheRevisionOrTheFileIsGoneFromCommons() = runTest {
        imageInfoBody = fileJson(sha1 = "newer999")
        revisionsBody = REVISIONS_WITHOUT_COPY_JSON
        assertThat(refetch().picture(copy)).isEqualTo(CommonsPictureAnswer.Refused)

        imageInfoBody = MISSING_FILE_JSON
        assertThat(refetch().picture(copy)).isEqualTo(CommonsPictureAnswer.Refused)
        assertThat(requests.none { it.contains("/thumb/") }).isTrue()
    }

    @Test
    fun downloadsALegacyCopyOnlyWhileCommonsStillCreditsItAlike() = runTest {
        val legacy = copy.copy(fileSha1 = null)
        assertThat(refetch().picture(legacy)).isInstanceOf(CommonsPictureAnswer.Picture::class.java)

        requests.clear()
        val recredited = legacy.copy(author = "Someone Else")
        assertThat(refetch().picture(recredited)).isEqualTo(CommonsPictureAnswer.Refused)
        assertThat(requests.none { it.contains("/thumb/") }).isTrue()
    }

    @Test
    fun sendsNothingOfflineOrUnderDataSaverAndSaysWhich() = runTest {
        conditions = TileNetworkConditions(isOnline = false)
        assertThat(refetch().picture(copy)).isEqualTo(CommonsPictureAnswer.Unanswered(CommonsRefetchHold.OFFLINE))

        conditions = TileNetworkConditions(isMetered = true, isDataSaverEnabled = true)
        assertThat(refetch().picture(copy))
            .isEqualTo(CommonsPictureAnswer.Unanswered(CommonsRefetchHold.DATA_SAVER))

        assertThat(requests).isEmpty()
    }

    @Test
    fun aFailedAnswerIsTemporaryAndTheNextTapAsksAfresh() = runTest {
        val refetch = refetch()
        imageInfoCode = 503
        assertThat(refetch.picture(copy)).isEqualTo(CommonsPictureAnswer.Unanswered(CommonsRefetchHold.UNANSWERED))

        imageInfoCode = 200
        thumbnailBytes = "<html>not an image</html>".toByteArray()
        assertThat(refetch.picture(copy)).isEqualTo(CommonsPictureAnswer.Unanswered(CommonsRefetchHold.UNANSWERED))

        thumbnailBytes = CommunityTestFixtures.TINY_JPEG_BYTES
        assertThat(refetch.picture(copy)).isInstanceOf(CommonsPictureAnswer.Picture::class.java)
    }

    @Test
    fun keepsNoThumbnailLongerThanAnyThumbnailCanBe() = runTest {
        thumbnailBytes = CommunityTestFixtures.TINY_JPEG_BYTES + ByteArray(16 * 1024 * 1024)

        assertThat(refetch().picture(copy)).isEqualTo(CommonsPictureAnswer.Unanswered(CommonsRefetchHold.UNANSWERED))
    }

    @Test
    fun keepsNoThumbnailRedirectedOffWikimediasImageHosts() = runTest {
        imageInfoBody = fileJson(sha1 = "abc123").replace("/thumb/b/b2/", "/redirect/b/b2/")

        assertThat(refetch().picture(copy)).isEqualTo(CommonsPictureAnswer.Unanswered(CommonsRefetchHold.UNANSWERED))
        assertThat(requests.last()).contains("/thumb/elsewhere.jpg")
    }

    @Test
    fun aRateLimitFromARejectedRedirectDoesNotHoldCommonsRequests() = runTest {
        val refetch = refetch()
        imageInfoBody = fileJson(sha1 = "abc123").replace("/thumb/b/b2/", "/redirect/b/b2/")
        redirectedThumbnailCode = 429

        assertThat(refetch.picture(copy)).isEqualTo(CommonsPictureAnswer.Unanswered(CommonsRefetchHold.UNANSWERED))
        assertThat(requests.last()).contains("/thumb/elsewhere.jpg")

        imageInfoBody = fileJson(sha1 = "abc123")
        assertThat(refetch.picture(copy)).isInstanceOf(CommonsPictureAnswer.Picture::class.java)
    }

    private fun kotlinx.coroutines.test.TestScope.refetch(): HttpCommonsPhotoRefetch {
        val redirectingClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val original = chain.request()
                val redirected = original.url.newBuilder()
                    .scheme("http")
                    .host(server.hostName)
                    .port(server.port)
                    .build()
                chain.proceed(original.newBuilder().url(redirected).build())
            }
            .build()
        val policy = object : TileNetworkPolicy {
            override val conditions: StateFlow<TileNetworkConditions> =
                MutableStateFlow(this@HttpCommonsPhotoRefetchTest.conditions)
            override val allowsInteractiveRequests: StateFlow<Boolean> = MutableStateFlow(true)
            override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
                TileNetworkPolicyEvaluator.evaluate(purpose, this@HttpCommonsPhotoRefetchTest.conditions)
        }
        val requests = WikimediaRequests(
            redirectingClient,
            policy,
            CommonsRequestGate(TestClock(1_780_000_000_000L)),
            UnconfinedTestDispatcher(testScheduler)
        )
        return HttpCommonsPhotoRefetch(requests)
    }

    private companion object {
        fun fileJson(sha1: String) = """
            {
              "query": {
                "normalized": [{ "from": "File:Falls.jpg", "to": "File:Falls.jpg" }],
                "pages": [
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
                        "sha1": "$sha1",
                        "timestamp": "2024-06-15T10:15:00Z",
                        "extmetadata": {
                          "Artist": { "value": "Clara Berg" },
                          "LicenseShortName": { "value": "CC BY-SA 4.0" },
                          "LicenseUrl": { "value": "https://creativecommons.org/licenses/by-sa/4.0/" }
                        }
                      }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()

        val REVISIONS_JSON = """
            {
              "query": {
                "pages": [
                  {
                    "pageid": 9002,
                    "title": "File:Falls.jpg",
                    "imageinfo": [
                      { "sha1": "newer999", "thumburl": "https://upload.wikimedia.org/wikipedia/commons/thumb/b/b2/Falls.jpg/960px-Falls.jpg" },
                      { "sha1": "abc123", "thumburl": "https://upload.wikimedia.org/wikipedia/commons/thumb/archive/b/b2/20240101000000%21Falls.jpg/960px-Falls.jpg" }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()

        val REVISIONS_WITHOUT_COPY_JSON = """
            {
              "query": {
                "pages": [
                  {
                    "pageid": 9002,
                    "title": "File:Falls.jpg",
                    "imageinfo": [
                      { "sha1": "newer999", "thumburl": "https://upload.wikimedia.org/wikipedia/commons/thumb/b/b2/Falls.jpg/960px-Falls.jpg" }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()

        val MISSING_FILE_JSON = """
            { "query": { "pages": [ { "ns": 6, "title": "File:Falls.jpg", "missing": true } ] } }
        """.trimIndent()
    }
}
