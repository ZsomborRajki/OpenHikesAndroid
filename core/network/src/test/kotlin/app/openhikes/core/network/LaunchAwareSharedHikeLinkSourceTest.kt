package app.openhikes.core.network

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.SharedHikeLoad
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.testing.SharedHikeFixtures
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LaunchAwareSharedHikeLinkSourceTest {
    private lateinit var server: MockWebServer
    private val id = SharedHikeFixtures.MADE_UP_ID

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun TestScope.source(config: LaunchConfig) = LaunchAwareSharedHikeLinkSource(
        http = HttpSharedHikeLinkSource(
            httpClient = OkHttpClient.Builder().retryOnConnectionFailure(false).build(),
            tileNetworkPolicy = OnlinePolicy,
            baseUrl = server.url("/").toString(),
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        ),
        launchConfigHolder = LaunchConfigHolder(config)
    )

    @Test
    fun aUiTestNeverReachesTheSite() = runTest {
        assertThat(source(LaunchConfig(isUiTesting = true)).load(id)).isEqualTo(SharedHikeLoad.Unavailable)
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun otherwiseTheSiteIsAsked() = runTest {
        server.enqueue(MockResponse(code = 404, body = """{"problem":"notFound"}"""))

        assertThat(source(LaunchConfig()).load(id)).isEqualTo(SharedHikeLoad.NotFound)
        assertThat(server.requestCount).isEqualTo(1)
    }

    private object OnlinePolicy : TileNetworkPolicy {
        private val current = TileNetworkConditions(isOnline = true)
        override val conditions: StateFlow<TileNetworkConditions> = MutableStateFlow(current)
        override val allowsInteractiveRequests: StateFlow<Boolean> = MutableStateFlow(true)

        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, current)
    }
}
