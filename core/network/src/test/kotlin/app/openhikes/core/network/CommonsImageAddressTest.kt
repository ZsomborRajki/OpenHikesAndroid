package app.openhikes.core.network

import app.openhikes.core.common.places.CommonsPhotoQuery
import app.openhikes.core.common.places.CommonsRevisionAnswer
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertWithMessage
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A picture comes from Wikimedia's own image hosts over HTTPS or not at all. Commons's answer is read
 * with that rule, and an address kept from an earlier answer meets it again before its download, so
 * both are held to one table, and a redirect to the same hosts.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CommonsImageAddressTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val sent = mutableListOf<String>()

    @Test
    fun commonsAnswersKeepOnlyItsOwnImageAddresses() {
        for ((address, isAllowed) in ADDRESSES) {
            val described = CommonsPhotoQuery.decodeImageInfo(answerNaming(address), ZoneOffset.UTC)
            assertWithMessage("described: $address").that(described.files.map { it.thumbnailUrl })
                .isEqualTo(if (isAllowed) listOf(address) else emptyList<String>())

            val revision = CommonsPhotoQuery.decodeRevisionThumbnail(SHA1, answerNaming(address))
            assertWithMessage("revision: $address").that(revision)
                .isEqualTo(
                    if (isAllowed) CommonsRevisionAnswer.Thumbnail(address) else CommonsRevisionAnswer.Refused
                )
        }
    }

    @Test
    fun aDownloadIsSentToTheSameAddressesAndToNoOther() = runTest {
        val source = source()
        val photo = CommunityTestFixtures.sampleCommonsPhotos().first().copy(localFilePath = null)
        for ((address, isAllowed) in ADDRESSES) {
            sent.clear()
            val downloaded = source.downloadPhoto(photo.copy(thumbnailUrl = address), folder.root.absolutePath)
            assertWithMessage("downloaded: $address").that(downloaded != null).isEqualTo(isAllowed)
            assertWithMessage("requests: $address").that(sent).hasSize(if (isAllowed) 1 else 0)
        }
    }

    @Test
    fun aRedirectIsHeldToTheSameHosts() {
        for ((address, isAllowed) in ADDRESSES - MALFORMED) {
            val url = checkNotNull(address.toHttpUrlOrNull()) { address }
            assertWithMessage("redirected: $address")
                .that(WikimediaRequests.Kind.COMMONS_IMAGE.acceptsRedirect(url)).isEqualTo(isAllowed)
        }
    }

    private fun TestScope.source(): HttpCommonsPhotoSource {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val clock = TestClock(1_780_000_000_000L)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            sent += chain.request().url.toString()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(CommunityTestFixtures.TINY_JPEG_BYTES.toResponseBody()).build()
        }.build()
        val policy = object : TileNetworkPolicy {
            override val conditions = MutableStateFlow(TileNetworkConditions())
            override val allowsInteractiveRequests = MutableStateFlow(true)
            override fun decide(purpose: TileNetworkPurpose) = TileNetworkDecision.Allowed
        }
        return HttpCommonsPhotoSource(
            wikimedia = WikimediaRequests(client, policy, CommonsRequestGate(clock), dispatcher),
            clock = clock,
            metaCacheDir = folder.root.resolve("meta"),
            ioDispatcher = dispatcher,
            phoneZone = { ZoneOffset.UTC }
        )
    }

    private companion object {
        const val SHA1 = "abc123"
        const val PATH = "/wikipedia/commons/thumb/b/b2/Falls.jpg/960px-Falls.jpg"

        /** Not addresses as [java.net.URI] reads them, though OkHttp would mend some of them. */
        val MALFORMED = setOf(
            "",
            PATH,
            "//upload.wikimedia.org$PATH",
            "upload.wikimedia.org$PATH",
            "https:$PATH",
            "https://$PATH",
            " https://upload.wikimedia.org$PATH",
            "https://upload.wikimedia.org/a file.jpg",
            "https://upload.wikimedia.org\\@example.org$PATH",
            // The Kelvin sign, which lower case turns into a plain k.
            "https://upload.wi\u212Aimedia.org$PATH",
            "https://upload%2Ewikimedia.org$PATH",
            "file:///upload.wikimedia.org$PATH",
            "ftp://upload.wikimedia.org$PATH",
            "javascript:alert(1)"
        )

        val ADDRESSES: Map<String, Boolean> = listOf(
            "https://upload.wikimedia.org$PATH",
            "https://thumb.wikimedia.org$PATH",
            "https://upload.wikimedia.org",
            "HTTPS://UPLOAD.Wikimedia.ORG$PATH",
            "https://upload.wikimedia.org:443$PATH",
            "https://upload.wikimedia.org:8443$PATH",
            "https://someone@upload.wikimedia.org$PATH",
            "https://upload.wikimedia.org$PATH?next=http://example.org#top"
        ).associateWith { true } + listOf(
            "http://upload.wikimedia.org$PATH",
            "http://upload.wikimedia.org:443$PATH",
            "https://example.org$PATH",
            "https://example.org/upload.wikimedia.org$PATH",
            "https://example.org/?https://upload.wikimedia.org$PATH",
            "https://example.org#@upload.wikimedia.org$PATH",
            "https://wikimedia.org$PATH",
            "https://commons.wikimedia.org$PATH",
            "https://a.upload.wikimedia.org$PATH",
            "https://upload.wikimedia.org.example.org$PATH",
            "https://upload-wikimedia.org$PATH",
            "https://uploadwikimedia.org$PATH",
            "https://notupload.wikimedia.org$PATH",
            "https://upload.wikimedia.org.$PATH",
            "https://upload.wikimedia.org@example.org$PATH",
            "https://upload.wikimedia.org:443@example.org$PATH",
            // A Cyrillic letter in place of the a.
            "https://uplo\u0430d.wikimedia.org$PATH",
            "https://127.0.0.1$PATH",
            "https://[::1]$PATH"
        ).associateWith { false } + MALFORMED.associateWith { false }

        fun answerNaming(address: String): ByteArray = """
            {
              "query": {
                "pages": [
                  {
                    "pageid": 9002,
                    "title": "File:Falls.jpg",
                    "imageinfo": [
                      {
                        "thumburl": ${JsonPrimitive(address)},
                        "descriptionurl": "https://commons.wikimedia.org/wiki/File:Falls.jpg",
                        "mime": "image/jpeg",
                        "width": 1600,
                        "height": 1200,
                        "sha1": "$SHA1",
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
        """.trimIndent().encodeToByteArray()
    }
}
