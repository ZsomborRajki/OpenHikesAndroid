package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LiveUpdatePolicyTest {
    private val baseMillis = 1_767_225_600_000L

    @Test
    fun controlsAndClockChangeImmediatelyWhileMetricsAndRouteNoiseStayThrottled() {
        for (kind in LiveUpdateKind.entries) {
            val arbiter = LiveUpdateArbiter()
            val moving = when (kind) {
                LiveUpdateKind.RECORDING -> LiveUpdateRunState.RECORDING
                LiveUpdateKind.FOLLOWING -> LiveUpdateRunState.FOLLOWING
            }
            val active = LiveUpdatePayload(kind, "session", "Trail", moving, 100.0)
            fun post(payload: LiveUpdatePayload) {
                assertThat(arbiter.submit(payload, baseMillis)).isEqualTo(LiveUpdateDecision.POST_IMMEDIATE)
            }
            post(active)
            post(active.copy(runState = LiveUpdateRunState.PAUSED))
            post(active)
            post(active.copy(runState = LiveUpdateRunState.AUTO_PAUSED))
            post(active)
            val waiting = active.copy(runState = LiveUpdateRunState.LOCATION_OFF)
            post(waiting)
            assertThat(arbiter.submit(waiting, baseMillis)).isEqualTo(LiveUpdateDecision.SUPPRESS)
            post(active)
            post(active.copy(timerStartEpochMillis = baseMillis))
            val ticking = active.copy(timerStartEpochMillis = baseMillis + 1L)
            assertThat(arbiter.submit(ticking, baseMillis)).isEqualTo(LiveUpdateDecision.SUPPRESS)
            post(ticking.copy(title = "Renamed Trail"))
            post(ticking)
            post(ticking.copy(isOnRoute = false))
            assertThat(arbiter.submit(ticking, baseMillis)).isEqualTo(LiveUpdateDecision.SUPPRESS)
            assertThat(arbiter.end(kind, baseMillis)).isNull()
            assertThat(arbiter.activeKind).isNull()
        }
    }

    @Test
    fun aStopwatchThatStartsFromAnotherMomentIsPostedOnceAndRoundingNever() {
        for (kind in LiveUpdateKind.entries) {
            val arbiter = LiveUpdateArbiter()
            val runState = when (kind) {
                LiveUpdateKind.RECORDING -> LiveUpdateRunState.RECORDING
                LiveUpdateKind.FOLLOWING -> LiveUpdateRunState.FOLLOWING
            }
            val shown = LiveUpdatePayload(kind, "s", "Trail", runState, 100.0, timerStartEpochMillis = baseMillis)
            fun startingAt(offsetMillis: Long, nowElapsedMillis: Long): LiveUpdateDecision =
                arbiter.submit(shown.copy(timerStartEpochMillis = baseMillis + offsetMillis), nowElapsedMillis)
            assertThat(arbiter.submit(shown, 0L)).isEqualTo(LiveUpdateDecision.POST_IMMEDIATE)

            for (jitter in listOf(3L, -3L, 1_999L, -1_999L)) {
                assertThat(startingAt(jitter, nowElapsedMillis = 600_000L)).isEqualTo(LiveUpdateDecision.SUPPRESS)
            }
            for (change in listOf(-3_600_000L, 0L, 3_600_000L)) {
                assertThat(startingAt(change, nowElapsedMillis = 600_001L)).isEqualTo(LiveUpdateDecision.POST_IMMEDIATE)
                assertThat(startingAt(change + 3L, nowElapsedMillis = 600_002L)).isEqualTo(LiveUpdateDecision.SUPPRESS)
            }
        }
    }

    @Test
    fun aStopwatchThatIsNotOnShowPostsNothingWhenItsStartMoves() {
        val standing =
            listOf(LiveUpdateRunState.PAUSED, LiveUpdateRunState.AUTO_PAUSED, LiveUpdateRunState.LOCATION_OFF)
        for (runState in standing) {
            val arbiter = LiveUpdateArbiter()
            val paused = LiveUpdatePayload(
                LiveUpdateKind.RECORDING,
                "s",
                "Trail",
                runState,
                100.0,
                timerStartEpochMillis = baseMillis
            )
            assertThat(arbiter.submit(paused, 0L)).isEqualTo(LiveUpdateDecision.POST_IMMEDIATE)

            val moved = paused.copy(timerStartEpochMillis = baseMillis - 3_600_000L)
            assertThat(arbiter.submit(moved, 600_000L)).isEqualTo(LiveUpdateDecision.SUPPRESS)
            assertThat(arbiter.submit(moved.copy(runState = LiveUpdateRunState.RECORDING), 600_001L))
                .isEqualTo(LiveUpdateDecision.POST_IMMEDIATE)
        }
    }

    @Test
    fun enforcesPrecedenceThrottlingFlipFloorsAndPauseBypass() {
        val arbiter = LiveUpdateArbiter()
        val follow = LiveUpdatePayload(
            kind = LiveUpdateKind.FOLLOWING,
            sessionId = "follow-1",
            title = "Ridge Trail",
            runState = LiveUpdateRunState.FOLLOWING,
            distanceMeters = 500.0
        )
        assertThat(arbiter.submit(follow, baseMillis)).isEqualTo(LiveUpdateDecision.POST_IMMEDIATE)

        val rec1 = LiveUpdatePayload(
            kind = LiveUpdateKind.RECORDING,
            sessionId = "rec-1",
            title = "Morning Hike",
            runState = LiveUpdateRunState.RECORDING,
            distanceMeters = 100.0
        )
        assertThat(arbiter.submit(rec1, baseMillis + 1_000L)).isEqualTo(LiveUpdateDecision.POST_IMMEDIATE)
        // Recording outranks following while active
        assertThat(arbiter.submit(follow.copy(distanceMeters = 900.0), baseMillis + 25_000L))
            .isEqualTo(LiveUpdateDecision.SUPPRESS)

        // Small update under 20s floor suppressed
        assertThat(arbiter.submit(rec1.copy(distanceMeters = 115.0), baseMillis + 10_000L))
            .isEqualTo(LiveUpdateDecision.SUPPRESS)

        // Update >= 20s and >= 25m delta posts
        assertThat(arbiter.submit(rec1.copy(distanceMeters = 130.0), baseMillis + 22_000L))
            .isEqualTo(LiveUpdateDecision.POST_IMMEDIATE)

        // Pause transition stops fix stream and bypasses throttle immediately
        assertThat(
            arbiter.submit(
                rec1.copy(distanceMeters = 130.0, runState = LiveUpdateRunState.PAUSED),
                baseMillis + 23_000L
            )
        ).isEqualTo(LiveUpdateDecision.POST_IMMEDIATE)

        // Ending recording restores suppressed following notification
        val restored = arbiter.end(LiveUpdateKind.RECORDING, baseMillis + 30_000L)
        assertThat(restored?.sessionId).isEqualTo("follow-1")
        assertThat(arbiter.activeKind).isEqualTo(LiveUpdateKind.FOLLOWING)
    }
}
