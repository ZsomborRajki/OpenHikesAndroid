package app.openhikes.core.network

import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Test

class HttpVectorTileManifestDataSourceTest {
    @Test
    fun cancellingTheReadEndsItsCallWithoutWaitingForTheServer() = runBlocking {
        StalledHttpServer.withTestIoDispatcher { ioDispatcher ->
            StalledHttpServer.stallBeforeHeaders().use { stalled ->
                val source = HttpVectorTileManifestDataSource(stalled.client(), stalled.baseUrl, ioDispatcher)

                stalled.assertCancelReleasesStalledRead(async(ioDispatcher) { source.fetchManifest() })
            }
        }
    }
}
