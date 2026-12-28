package app.openhikes.core.network

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.OfflineCountriesLaunchScenarios
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LaunchAwareOfflineCountryServerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val launch = LaunchConfigHolder(LaunchConfig(isUiTesting = true))
    private val requests = AtomicInteger()

    @Test
    fun openingOfflineMapsWithoutAScenarioUsesOnlyTheBundledCatalog() = runTest {
        val server = server()
        val catalog = server.fetchManifest()
        assertThat(catalog.readableCountries).isNotEmpty()
        val file = catalog.readableCountries.first().files.first()
        assertThat(server.fileUrl(file)).startsWith("https://offline-countries.invalid/")
        val download = runCatching {
            server.downloadFile(file, folder.newFile(), folder.newFile()) {}
        }
        assertThat(download.exceptionOrNull()).isInstanceOf(IOException::class.java)

        launch.mergeWith { it.copy(simulatesOffline = true) }
        assertThat(server.fetchManifest()).isEqualTo(catalog)
        launch.mergeWith { it.copy(offlineCountriesScenarioName = OfflineCountriesLaunchScenarios.DOWNLOADED) }
        assertThat(server.fetchManifest()).isEqualTo(catalog)
        assertThat(requests.get()).isEqualTo(0)
    }

    @Test
    fun refusedMissingSignalAndUnknownScenariosNeverReachHttpButProductionDoes() = runTest {
        val server = server()
        val scenarios = listOf(
            OfflineCountriesLaunchScenarios.REFUSED,
            OfflineCountriesLaunchScenarios.NO_SIGNAL,
            "unknown"
        )
        for (scenario in scenarios) {
            launch.mergeWith { it.copy(offlineCountriesScenarioName = scenario) }
            val result = runCatching { server.fetchManifest() }
            assertThat(result.exceptionOrNull()).isInstanceOf(IOException::class.java)
        }
        assertThat(requests.get()).isEqualTo(0)

        launch.mergeWith { LaunchConfig.Production }
        val production = runCatching { server.fetchManifest() }
        assertThat(production.exceptionOrNull()).hasMessageThat().isEqualTo("Intercepted HTTP")
        assertThat(requests.get()).isEqualTo(1)
    }

    private fun TestScope.server(): OfflineCountryServer {
        val client = OkHttpClient.Builder().addInterceptor {
            requests.incrementAndGet()
            throw IOException("Intercepted HTTP")
        }.build()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val http = HttpOfflineCountryServer(client, client, "https://example.invalid", dispatcher)
        return LaunchAwareOfflineCountryServer(http, launch, dispatcher)
    }
}
