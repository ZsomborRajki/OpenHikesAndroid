package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HikeWarningStateTest {
    private val t0 = 1_700_000_000_000L
    private val hikeId = HikeId("ridge-loop")
    private val trailTitle = "Ridge Loop"

    @Test
    fun offTrailProposalPreservesIdentityInHysteresisBandAndRetractsOnRefusedPost() {
        var nextId = 1
        val state = HikeWarningState(idGenerator = { "id-${nextId++}" })

        assertThat(state.observeOffTrail(250.0, hikeId, trailTitle, t0)).isFalse()
        assertThat(state.observeOffTrail(260.0, hikeId, trailTitle, t0 + HikeReminderPolicy.OFF_TRAIL_DWELL_MILLIS))
            .isTrue()
        val id = state.pendingId(HikeReminderKind.LEFT_THE_TRAIL)
        assertThat(id).isEqualTo("id-1")

        // Moving into the hysteresis band (75..150 m) keeps the pending proposal with updated distance.
        val bandTime = t0 + HikeReminderPolicy.OFF_TRAIL_DWELL_MILLIS + 10_000L
        assertThat(state.observeOffTrail(110.0, hikeId, trailTitle, bandTime)).isFalse()
        assertThat(state.pendingId(HikeReminderKind.LEFT_THE_TRAIL)).isEqualTo("id-1")

        // Taking commits the watch and returns the latest payload.
        val taken = state.take(
            HikeReminderKind.LEFT_THE_TRAIL,
            "id-1",
            t0 + HikeReminderPolicy.OFF_TRAIL_DWELL_MILLIS + 15_000L
        )
        assertThat(taken).isNotNull()
        val payload = taken?.payload as HikeReminderPayload.LeftTheTrail
        assertThat(payload.offRouteMeters).isWithin(0.01).of(110.0)
        assertThat(state.pendingId(HikeReminderKind.LEFT_THE_TRAIL)).isNull()

        // Refused post retracts commitment and restores the proposal while still off trail.
        state.retract(HikeReminderKind.LEFT_THE_TRAIL, "id-1")
        assertThat(state.pendingId(HikeReminderKind.LEFT_THE_TRAIL)).isEqualTo("id-1")

        // True rejoin clears pending and spent warnings.
        val rejoinTime = t0 + HikeReminderPolicy.OFF_TRAIL_DWELL_MILLIS + 30_000L
        assertThat(state.observeOffTrail(30.0, hikeId, trailTitle, rejoinTime)).isFalse()
        assertThat(state.isOffTrail).isFalse()
        assertThat(state.pendingId(HikeReminderKind.LEFT_THE_TRAIL)).isNull()
    }

    @Test
    fun afterDarkProposalExpiresAtDuskAndCancelsWhenEstimateImproves() {
        var nextId = 1
        val state = HikeWarningState(idGenerator = { "dusk-${nextId++}" })
        val dusk = t0 + 2L * 3_600_000L

        assertThat(state.estimateFinish(dusk + 20L * 60_000L, dusk, hikeId, trailTitle, t0)).isTrue()
        assertThat(state.pendingId(HikeReminderKind.AFTER_DARK)).isEqualTo("dusk-1")

        // Cannot take once dusk has passed.
        assertThat(state.take(HikeReminderKind.AFTER_DARK, "dusk-1", dusk)).isNull()

        // Fresh proposal before dusk succeeds, then retracts when refused, unless cancelled first.
        assertThat(state.estimateFinish(dusk + 25L * 60_000L, dusk, hikeId, trailTitle, t0 + 60_000L)).isTrue()
        val id2 = checkNotNull(state.pendingId(HikeReminderKind.AFTER_DARK))
        val taken = state.take(HikeReminderKind.AFTER_DARK, id2, t0 + 70_000L)
        assertThat(taken?.kind).isEqualTo(HikeReminderKind.AFTER_DARK)

        // Pace speeds up to finish before dusk while post is in flight -> retract leaves nothing pending.
        assertThat(state.estimateFinish(dusk - 10L * 60_000L, dusk, hikeId, trailTitle, t0 + 80_000L)).isFalse()
        state.retract(HikeReminderKind.AFTER_DARK, id2)
        assertThat(state.pendingId(HikeReminderKind.AFTER_DARK)).isNull()
    }

    @Test
    fun inAppDepartureWatchIsIndependentOfBannerWatchAndResetsOnStopFollowing() {
        val state = HikeWarningState()

        assertThat(state.observeDeparture(220.0, t0)).isFalse()
        assertThat(state.observeDeparture(220.0, t0 + HikeReminderPolicy.OFF_TRAIL_DWELL_MILLIS)).isTrue()
        // Staying off-trail does not ask twice.
        assertThat(state.observeDeparture(220.0, t0 + HikeReminderPolicy.OFF_TRAIL_DWELL_MILLIS * 2)).isFalse()

        state.stopFollowing()
        assertThat(state.observeDeparture(220.0, t0 + HikeReminderPolicy.OFF_TRAIL_DWELL_MILLIS * 3)).isFalse()
        assertThat(state.observeDeparture(220.0, t0 + HikeReminderPolicy.OFF_TRAIL_DWELL_MILLIS * 4)).isTrue()
    }
}
