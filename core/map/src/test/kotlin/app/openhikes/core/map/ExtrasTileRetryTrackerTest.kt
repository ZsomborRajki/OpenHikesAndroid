package app.openhikes.core.map

import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.TileNetworkPolicy
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.maplibre.compose.sources.TileCoordinate

@OptIn(ExperimentalCoroutinesApi::class)
class ExtrasTileRetryTrackerTest {
    private val tile = TileCoordinate(zoomLevel = 14, x = 8551, y = 5789)
    private val busy = Result.failure<ByteArray>(TileUnavailableException("busy"))
    private val read = Result.success(byteArrayOf(1))
    private val policy = FakePolicy()
    private var now = 0L
    private val tracker = ExtrasTileRetryTracker(policy, nowMs = { now })

    private fun dueAt(millis: Long, isVisible: Boolean = true): List<TileCoordinate> {
        now = millis
        return tracker.popDueRetries { isVisible }
    }

    @Test
    fun theDelayGrowsWithEachFailureAndSuccessStartsItOver() = runTest {
        tracker.record(tile, busy)
        assertThat(dueAt(60_999)).isEmpty()
        assertThat(dueAt(61_000)).containsExactly(tile)
        assertThat(dueAt(900_000)).isEmpty()

        tracker.record(tile, busy)
        assertThat(dueAt(900_000 + 121_999)).isEmpty()
        assertThat(dueAt(900_000 + 122_000)).containsExactly(tile)

        tracker.record(tile, read)
        assertThat(dueAt(2_000_000)).isEmpty()
        tracker.record(tile, busy)
        assertThat(dueAt(2_061_000)).containsExactly(tile)
    }

    @Test
    fun aTileOutOfViewKeepsItsTurnUntilItIsBack() = runTest {
        tracker.record(tile, busy)

        assertThat(dueAt(61_000, isVisible = false)).isEmpty()
        assertThat(dueAt(600_000, isVisible = true)).containsExactly(tile)
    }

    @Test
    fun nothingIsAskedForWithoutTheNetworkAndTheTileIsOnceItReturns() = runTest {
        policy.allowed.value = false
        tracker.record(tile, busy)
        val invalidated = mutableListOf<TileCoordinate>()
        backgroundScope.launch { tracker.collectInvalidations({ true }, invalidated::add) }
        now = 600_000
        testScheduler.advanceTimeBy(600_000)
        assertThat(invalidated).isEmpty()

        policy.allowed.value = true
        testScheduler.runCurrent()

        assertThat(invalidated).containsExactly(tile)
    }

    private class FakePolicy : TileNetworkPolicy {
        val allowed = MutableStateFlow(true)
        override val conditions: StateFlow<TileNetworkConditions> = MutableStateFlow(TileNetworkConditions())
        override val allowsInteractiveRequests: StateFlow<Boolean> = allowed
        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, TileNetworkConditions(isOnline = allowed.value))
    }
}
