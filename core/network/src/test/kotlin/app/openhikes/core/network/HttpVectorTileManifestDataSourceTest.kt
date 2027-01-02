package app.openhikes.core.network

import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockWebServer
import okhttp3.Cache
import okhttp3.OkHttpClient
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HttpVectorTileManifestDataSourceTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun aManifestTooLongIsAFailureTheHttpCacheDoesNotKeep() = runTest {
        val limit = HttpVectorTileManifestDataSource.MAX_MANIFEST_BYTES
        MockWebServer().use { server ->
            for (length in listOf(limit + 1, limit)) {
                server.enqueue(paddedAnswer(MANIFEST, length).addHeader("Cache-Control", "max-age=3600").build())
            }
            server.start()
            Cache(tempFolder.root, 4L * limit).use { cache ->
                val client = OkHttpClient.Builder().cache(cache).build()
                val dispatcher = StandardTestDispatcher(testScheduler)
                val source = HttpVectorTileManifestDataSource(client, server.url("/").toString(), dispatcher)

                assertThat(runCatching { source.fetchManifest() }.exceptionOrNull())
                    .isInstanceOf(IOException::class.java)

                // The long one was not kept, and the one at the limit is, as any other.
                repeat(2) { assertThat(source.fetchManifest().revision).isEqualTo(12) }
                assertThat(server.requestCount).isEqualTo(2)
            }
        }
    }

    @Test
    fun cancellingTheReadEndsItsCallWithoutWaitingForTheServer() = runBlocking {
        StalledHttpServer.withTestIoDispatcher { ioDispatcher ->
            StalledHttpServer.stallBeforeHeaders().use { stalled ->
                val source = HttpVectorTileManifestDataSource(stalled.client(), stalled.baseUrl, ioDispatcher)

                stalled.assertCancelReleasesStalledRead(async(ioDispatcher) { source.fetchManifest() })
            }
        }
    }

    private companion object {
        const val MANIFEST = """{"version":1,"revision":12,"basemaps":[],"extras":[]}"""
    }
}
