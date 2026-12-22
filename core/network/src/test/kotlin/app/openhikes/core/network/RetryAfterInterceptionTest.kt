package app.openhikes.core.network

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.AppBuildInfo
import app.openhikes.core.network.di.NetworkProvidesModule
import com.google.common.truth.Truth.assertWithMessage
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Request
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Every client the app sends requests with, asked for an answer OkHttp would act on by itself. */
@RunWith(RobolectricTestRunner::class)
class RetryAfterInterceptionTest {
    @Test
    fun everyClientSendsOnceAndGetsRetryAfterAsItWasSent() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val buildInfo = AppBuildInfo("1.0", 1)
        val clients = mapOf(
            "tiles" to NetworkProvidesModule.provideTileOkHttpClient(buildInfo),
            "previews" to NetworkProvidesModule.providePreviewTileOkHttpClient(context, buildInfo),
            "manifests" to NetworkProvidesModule.provideManifestOkHttpClient(context, buildInfo),
            "downloads" to NetworkProvidesModule.provideDownloadOkHttpClient(buildInfo)
        )
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val (code, retryAfter) = request.url.pathSegments
                    return MockResponse.Builder().code(code.toInt()).addHeader("Retry-After", retryAfter).build()
                }
            }
            server.start()
            for ((name, client) in clients) {
                for (path in listOf("503/0", "503/2147483648", "503/120", "408/0", "408/2147483648", "429/60")) {
                    val requestsBefore = server.requestCount
                    val call = client.newCall(Request.Builder().url(server.url("/$path")).build())

                    val received = call.execute().use { "${it.code}/${it.header("Retry-After")}" }

                    assertWithMessage("$name $path").that(received).isEqualTo(path)
                    assertWithMessage("$name $path").that(server.requestCount - requestsBefore).isEqualTo(1)
                }
            }
        }
    }
}
