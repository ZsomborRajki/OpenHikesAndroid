package app.openhikes.core.network

import app.openhikes.core.common.sync.DriveAccessDeniedException
import app.openhikes.core.common.sync.DriveFile
import app.openhikes.core.common.sync.DriveFileMissingException
import app.openhikes.core.common.sync.DriveGrant
import app.openhikes.core.common.sync.DriveStorageFullException
import app.openhikes.core.model.DriveAccount
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HttpDriveFilesTest {
    private lateinit var server: MockWebServer
    private val grant = DriveGrant.Access("only-in-the-header")
    private val item = """{"id":"id-1","name":"openhikes-hike-v1-hill"}"""
    private val file = DriveFile("id-1", "hill")

    @Before
    fun open() {
        server = MockWebServer().apply { start() }
    }

    @After
    fun close() {
        server.close()
    }

    @Test
    fun checksTheAccountAndWalksEveryPageOfTheHiddenAppFolder() = runTest {
        val drive = client()
        server.enqueue(MockResponse(body = """{"user":{"emailAddress":"alex@example.org","permissionId":"42"}}"""))
        server.enqueue(MockResponse(body = """{"files":[],"nextPageToken":"a+b"}"""))
        server.enqueue(MockResponse(body = """{"files":[$item],"incompleteSearch":false}"""))
        assertThat(drive.account(grant)).isEqualTo(DriveAccount("42", "alex@example.org"))
        assertThat(drive.list(grant)).containsExactly(file)
        val about = server.takeRequest()
        assertThat(about.url.encodedPath).isEqualTo("/drive/v3/about")
        assertThat(about.url.queryParameter("fields")).isEqualTo("user(permissionId,emailAddress)")
        repeat(2) { page ->
            val request = server.takeRequest()
            assertThat(request.url.queryParameter("pageToken")).isEqualTo(if (page == 0) null else "a+b")
            assertThat(request.url.queryParameter("spaces")).isEqualTo("appDataFolder")
            assertThat(request.url.queryParameter("q")).contains("openhikes-hike-v1-")
            assertThat(request.headers["Authorization"]).isEqualTo("Bearer only-in-the-header")
            assertThat(request.url.toString()).doesNotContain(grant.token)
        }
    }

    @Test
    fun sendsOneMultipartFileToAppDataAndOnlyRemovesThatFileById() = runTest {
        val drive = client()
        server.enqueue(MockResponse(body = item))
        server.enqueue(MockResponse(body = "revision"))
        server.enqueue(MockResponse(code = 204))
        server.enqueue(MockResponse(code = 404))
        val created = drive.create(grant, "hill", "revision".toByteArray())
        assertThat(created).isEqualTo(file)
        val create = server.takeRequest()
        assertThat(create.method).isEqualTo("POST")
        assertThat(create.url.encodedPath).isEqualTo("/upload/drive/v3/files")
        assertThat(create.url.queryParameter("uploadType")).isEqualTo("multipart")
        assertThat(create.headers["Content-Type"]).startsWith("multipart/related")
        val body = checkNotNull(create.body).utf8()
        assertThat(body).contains(""""parents":["appDataFolder"]""")
        assertThat(body).contains("openhikes-hike-v1-hill")
        assertThat(body).contains("revision")
        assertThat(body).doesNotContain(grant.token)
        assertThat(drive.read(grant, file).decodeToString()).isEqualTo("revision")
        val read = server.takeRequest()
        assertThat(read.url.queryParameter("alt")).isEqualTo("media")
        assertThat(read.url.encodedPath).isEqualTo("/drive/v3/files/id-1")
        repeat(2) {
            drive.remove(grant, file)
            val delete = server.takeRequest()
            assertThat(delete.method).isEqualTo("DELETE")
            assertThat(delete.url.encodedPath).isEqualTo("/drive/v3/files/id-1")
        }
    }

    @Test
    fun reservesFileIdsInTheAppFolderAndUploadsUnderOne() = runTest {
        val drive = client()
        server.enqueue(MockResponse(body = """{"ids":["id-1","id-2"],"space":"appDataFolder"}"""))
        server.enqueue(MockResponse(body = """{"ids":["id-1"]}"""))
        server.enqueue(MockResponse(body = """{"ids":["../unsafe","id-2"]}"""))
        server.enqueue(MockResponse(body = item))
        server.enqueue(MockResponse(body = item))
        assertThat(drive.newIds(grant, 2)).containsExactly("id-1", "id-2").inOrder()
        val request = server.takeRequest()
        assertThat(request.url.encodedPath).isEqualTo("/drive/v3/files/generateIds")
        assertThat(request.url.queryParameter("space")).isEqualTo("appDataFolder")
        assertThat(request.url.queryParameter("count")).isEqualTo("2")
        repeat(2) {
            assertThat(runCatching { drive.newIds(grant, 2) }.exceptionOrNull()).isInstanceOf(IOException::class.java)
            server.takeRequest()
        }
        assertThat(drive.create(grant, "hill", byteArrayOf(3), "id-1")).isEqualTo(file)
        assertThat(checkNotNull(server.takeRequest().body).utf8()).contains(""""id":"id-1"""")
        drive.create(grant, "hill", byteArrayOf(3))
        assertThat(checkNotNull(server.takeRequest().body).utf8()).doesNotContain(""""id"""")
    }

    @Test
    fun largeHikeUploadsToASameOriginSessionOnly() = runTest {
        val drive = client()
        val contents = ByteArray(5_000_001)
        server.enqueue(MockResponse.Builder().addHeader("Location", server.url("/session")).build())
        server.enqueue(MockResponse(body = item))
        assertThat(drive.create(grant, "hill", contents)).isEqualTo(file)
        val start = server.takeRequest()
        assertThat(start.url.queryParameter("uploadType")).isEqualTo("resumable")
        assertThat(start.headers["X-Upload-Content-Length"]).isEqualTo(contents.size.toString())
        val upload = server.takeRequest()
        assertThat(upload.method).isEqualTo("PUT")
        assertThat(upload.url.encodedPath).isEqualTo("/session")
        assertThat(upload.body?.size).isEqualTo(contents.size.toLong())
        server.enqueue(MockResponse.Builder().addHeader("Location", "https://example.invalid/session").build())
        val refused = runCatching { drive.create(grant, "hill", contents) }
        assertThat(refused.exceptionOrNull()).isInstanceOf(IOException::class.java)
        assertThat(server.requestCount).isEqualTo(3)
    }

    @Test
    fun redirectsCannotForwardTokensOrUploadsAndOnlyUnauthorizedResponsesRequestNewAccess() = runTest {
        val drive = client()
        server.enqueue(MockResponse.Builder().code(307).addHeader("Location", server.url("/other")).build())
        server.enqueue(MockResponse(code = 401))
        server.enqueue(MockResponse(code = 403))
        assertThat(runCatching { drive.read(grant, file) }.exceptionOrNull()).isInstanceOf(IOException::class.java)
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(runCatching { drive.list(grant) }.exceptionOrNull())
            .isInstanceOf(DriveAccessDeniedException::class.java)
        val denied = runCatching { drive.create(grant, "hill", byteArrayOf(3)) }.exceptionOrNull()
        assertThat(denied).isInstanceOf(IOException::class.java)
        assertThat(denied).isNotInstanceOf(DriveAccessDeniedException::class.java)
    }

    @Test
    fun onlyAReadOfAFileThatIsGoneReportsItMissing() = runTest {
        val drive = client()
        repeat(3) { server.enqueue(MockResponse(code = 404)) }
        server.enqueue(MockResponse(code = 500))
        val gone = runCatching { drive.read(grant, file) }.exceptionOrNull()
        assertThat(gone).isInstanceOf(DriveFileMissingException::class.java)
        val others = listOf(
            runCatching { drive.list(grant) },
            runCatching { drive.create(grant, "hill", byteArrayOf(3)) },
            runCatching { drive.read(grant, file) }
        )
        for (failure in others.map { it.exceptionOrNull() }) {
            assertThat(failure).isInstanceOf(IOException::class.java)
            assertThat(failure).isNotInstanceOf(DriveFileMissingException::class.java)
        }
    }

    @Test
    fun aFullAccountIsToldApartOnBothKindsOfUpload() = runTest {
        val drive = client()
        val full = refusal("storageQuotaExceeded")
        server.enqueue(MockResponse(code = 403, body = full))
        server.enqueue(MockResponse(code = 403, body = full))
        server.enqueue(MockResponse.Builder().addHeader("Location", server.url("/session")).build())
        server.enqueue(MockResponse(code = 403, body = full))
        for (size in listOf(3, LARGE, LARGE)) {
            val refused = runCatching { drive.create(grant, "hill", ByteArray(size)) }.exceptionOrNull()
            assertThat(refused).isInstanceOf(DriveStorageFullException::class.java)
        }
        assertThat(server.requestCount).isEqualTo(4)
    }

    @Test
    fun aLostReplyIsNeverFollowedByASecondUploadThatCouldBeRefused() = runTest {
        // Unlike in the other tests, this is how the app's own client is set up.
        val drive = client(OkHttpClient())
        for (size in listOf(3, LARGE)) {
            server.enqueue(MockResponse(body = """{"files":[]}"""))
            if (size == LARGE) {
                server.enqueue(MockResponse.Builder().addHeader("Location", server.url("/session")).build())
            }
            // The whole upload arrives. A second one would find the account full.
            server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build())
            server.enqueue(MockResponse(code = 403, body = refusal("storageQuotaExceeded")))
            drive.list(grant)
            val lost = runCatching { drive.create(grant, "hill", ByteArray(size)) }.exceptionOrNull()
            assertThat(lost).isInstanceOf(IOException::class.java)
            assertThat(lost).isNotInstanceOf(DriveStorageFullException::class.java)
            val unused = runCatching { drive.list(grant) }.exceptionOrNull()
            assertThat(unused).isInstanceOf(DriveStorageFullException::class.java)
        }
        assertThat(server.requestCount).isEqualTo(7)
    }

    @Test
    fun rateLimitsAndUnreadableRefusalsAreNotAFullAccount() = runTest {
        val drive = client()
        val others = listOf(
            MockResponse(code = 403, body = refusal("rateLimitExceeded")),
            MockResponse(code = 403, body = refusal("userRateLimitExceeded")),
            MockResponse(code = 429, body = refusal("rateLimitExceeded")),
            MockResponse(code = 500, body = refusal("storageQuotaExceeded")),
            MockResponse(code = 403),
            MockResponse(code = 403, body = "<html>storageQuotaExceeded</html>"),
            MockResponse(code = 403, body = """{"error":"storageQuotaExceeded"}"""),
            MockResponse(code = 403, body = """{"error":{"code":403}}"""),
            MockResponse(code = 403, body = refusal("storageQuotaExceeded") + " ".repeat(1024 * 1024))
        )
        for (answer in others) {
            server.enqueue(answer)
            val refused = runCatching { drive.create(grant, "hill", byteArrayOf(3)) }.exceptionOrNull()
            assertThat(refused).isInstanceOf(IOException::class.java)
            assertThat(refused).isNotInstanceOf(DriveStorageFullException::class.java)
        }
    }

    @Test
    fun incompleteMalformedAndCyclicListingsNeverCountAsAnEmptyDrive() = runTest {
        val drive = client()
        server.enqueue(MockResponse(body = """{"files":[],"incompleteSearch":true}"""))
        server.enqueue(MockResponse(body = """{"files":[{"id":"../unsafe","name":"openhikes-hike-v1-hill"}]}"""))
        server.enqueue(MockResponse(body = """{"files":[],"nextPageToken":"next"}"""))
        server.enqueue(MockResponse(body = """{"files":[],"nextPageToken":"next"}"""))
        repeat(3) { assertThat(runCatching { drive.list(grant) }.isFailure).isTrue() }
        assertThat(server.requestCount).isEqualTo(4)
    }

    @Test
    fun aNetworkDenialBetweenPagesStopsBeforeTheNextRequest() = runTest {
        var decisions = 0
        val drive = client { ++decisions == 1 }
        server.enqueue(MockResponse(body = """{"files":[],"nextPageToken":"next"}"""))
        server.enqueue(MockResponse(body = """{"files":[]}"""))

        assertThat(runCatching { drive.list(grant) }.exceptionOrNull()).isInstanceOf(IOException::class.java)
        assertThat(server.requestCount).isEqualTo(1)
    }

    private fun refusal(reason: String) =
        """{"error":{"errors":[{"domain":"global","reason":"$reason","message":"No."}],"code":403,"message":"No."}}"""

    private fun TestScope.client(
        http: OkHttpClient = OkHttpClient.Builder().retryOnConnectionFailure(false).build(),
        requestAllowed: suspend () -> Boolean = { true }
    ) = HttpDriveFiles(
        http,
        UnconfinedTestDispatcher(testScheduler),
        server.url("/"),
        requestAllowed
    )

    private companion object {
        const val LARGE = 5_000_001
    }
}
