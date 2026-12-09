package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WeatherRequestStateTest {
    private val policy = WeatherPollingPolicy.Standard
    private val t0 = 1_750_000_000_000L

    @Test
    fun freshnessAndMovementFloorsGovernRequestsAndOwedMovements() {
        val state = WeatherRequestState()
        assertThat(state.shouldRequest("me", WeatherRequestReason.FOCUS, t0, policy)).isTrue()
        state.recordSuccess("me", t0)

        // Focus within freshness window (15m) does not refetch; asked/movement wait for 60s floor.
        assertThat(state.shouldRequest("me", WeatherRequestReason.FOCUS, t0 + 30_000L, policy)).isFalse()
        assertThat(state.shouldRequest("me", WeatherRequestReason.MOVEMENT, t0 + 30_000L, policy)).isFalse()

        // Deferred movement makes subject come due at 60s instead of 15m.
        assertThat(state.nextEligibleEpochMillis("me", policy)).isEqualTo(t0 + policy.minimumRequestMillis)
        assertThat(state.shouldRequest("me", WeatherRequestReason.EXPIRY, t0 + policy.minimumRequestMillis, policy))
            .isTrue()
    }

    @Test
    fun failureBackoffLadderIsHonoredEvenOnExplicitFocusOrAsk() {
        val state = WeatherRequestState()
        assertThat(state.hasPendingFailure("me")).isFalse()
        state.recordFailure("me", t0, policy)
        assertThat(state.hasPendingFailure("me")).isTrue()
        assertThat(state.nextEligibleEpochMillis("me", policy)).isEqualTo(t0 + 5_000L)
        assertThat(state.shouldRequest("me", WeatherRequestReason.FOCUS, t0 + 4_000L, policy)).isFalse()
        assertThat(state.shouldRequest("me", WeatherRequestReason.ASKED, t0 + 4_000L, policy)).isFalse()
        assertThat(state.shouldRequest("me", WeatherRequestReason.FOCUS, t0 + 5_000L, policy)).isTrue()

        // Second failure steps to 30s backoff.
        state.recordFailure("me", t0 + 5_000L, policy)
        assertThat(state.hasPendingFailure("me")).isTrue()
        assertThat(state.nextEligibleEpochMillis("me", policy)).isEqualTo(t0 + 35_000L)

        // Explicit clearBackoff allows immediate user retry.
        state.clearBackoff("me")
        assertThat(state.hasPendingFailure("me")).isFalse()
        assertThat(state.shouldRequest("me", WeatherRequestReason.ASKED, t0 + 6_000L, policy)).isTrue()

        // Recording a failure then a success clears pending failure.
        state.recordFailure("me", t0 + 7_000L, policy)
        assertThat(state.hasPendingFailure("me")).isTrue()
        state.recordSuccess("me", t0 + 8_000L)
        assertThat(state.hasPendingFailure("me")).isFalse()
    }

    @Test
    fun lruEvictionKeepsActiveInFrontSubjectAlive() {
        val state = WeatherRequestState()
        state.recordSuccess("front", t0)
        for (i in 1..10) {
            state.recordSuccess("bg-$i", t0 + i * 1_000L, keepingInFront = "front")
        }
        // "front" was never evicted despite 10 background arrivals.
        assertThat(state.shouldRequest("front", WeatherRequestReason.FOCUS, t0 + 20_000L, policy)).isFalse()
        // Earliest background subjects were evicted.
        assertThat(state.shouldRequest("bg-1", WeatherRequestReason.FOCUS, t0 + 20_000L, policy)).isTrue()
    }
}
