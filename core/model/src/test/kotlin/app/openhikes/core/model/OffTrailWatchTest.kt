package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OffTrailWatchTest {
    @Test
    fun reportsOnceAfterDwellAndRearmsOnlyAfterRejoining() {
        val watch = OffTrailWatch()
        val t0 = 1_000_000L

        // Unmatched observation changes nothing.
        val (w0, fired0) = watch.observe(null, t0)
        assertThat(fired0).isFalse()
        assertThat(w0.isOffTrail).isFalse()

        // First fix past 150 m starts dwell clock without reporting yet.
        val (w1, fired1) = w0.observe(180.0, t0)
        assertThat(fired1).isFalse()
        assertThat(w1.isOffTrail).isTrue()

        // Before 120 s dwell -> still false.
        val (w2, fired2) = w1.observe(190.0, t0 + 90_000L)
        assertThat(fired2).isFalse()

        // At 120 s dwell -> fires once.
        val (w3, fired3) = w2.observe(200.0, t0 + 120_000L)
        assertThat(fired3).isTrue()

        // Staying off-trail does not repeat.
        val (w4, fired4) = w3.observe(220.0, t0 + 300_000L)
        assertThat(fired4).isFalse()

        // Hysteresis band (75..150 m) neither reports nor re-arms.
        val (w5, fired5) = w4.observe(110.0, t0 + 360_000L)
        assertThat(fired5).isFalse()
        assertThat(w5.isOffTrail).isTrue()

        // Rejoining <= 75 m re-arms for a future departure.
        val (w6, fired6) = w5.observe(40.0, t0 + 400_000L)
        assertThat(fired6).isFalse()
        assertThat(w6.isOffTrail).isFalse()

        val (w7, _) = w6.observe(180.0, t0 + 500_000L)
        val (_, fired8) = w7.observe(180.0, t0 + 620_000L)
        assertThat(fired8).isTrue()
    }

    @Test
    fun pausedMovementWatchTriggersOnDistanceOrBurstAndCapsAtThree() {
        val watch = PausedMovementWatch()
        val t0 = 1_000_000L

        val (w1, f1) = watch.observe(100.0, t0)
        assertThat(f1).isFalse()

        // 260 m burst within 60 s triggers pace rule.
        val (w2, f2) = w1.observe(360.0, t0 + 60_000L)
        assertThat(f2).isTrue()
        val (w3, owed) = w2.spendReminder(t0 + 60_000L)
        assertThat(owed).isWithin(0.01).of(360.0)
        assertThat(w3.remindersSent).isEqualTo(1)

        // Quiet period blocks immediate re-trigger even past 500 m.
        val (w4, f4) = w3.observe(1_000.0, t0 + 120_000L)
        assertThat(f4).isFalse()

        // After 15 min quiet floor -> second reminder fires.
        val (w5, f5) = w4.observe(1_000.0, t0 + 60_000L + HikeReminderPolicy.QUIET_FOR_MILLIS)
        assertThat(f5).isTrue()
        val (w6, _) = w5.spendReminder(t0 + 60_000L + HikeReminderPolicy.QUIET_FOR_MILLIS)
        assertThat(w6.remindersSent).isEqualTo(2)
    }

    @Test
    fun pausedMovementWatchRefundRestoresAllowanceAndReplaysSamplesAndDrops() {
        val t0 = 1_000_000L
        val later = t0 + HikeReminderPolicy.QUIET_FOR_MILLIS + 60_000L

        val (before, earned) = PausedMovementWatch().observe(600.0, t0)
        assertThat(earned).isTrue()
        val (spent, spending) = before.spend(t0)
        assertThat(spending).isNotNull()
        assertThat(spent.remindersSent).isEqualTo(1)

        // Plain refund restores pre-spend state.
        val refunded = spent.refund(checkNotNull(spending))
        assertThat(refunded).isEqualTo(before)
        assertThat(refunded.remindersSent).isEqualTo(0)
        assertThat(refunded.owedMeters).isWithin(0.01).of(600.0)

        // Refund after a second spend takes nothing back.
        val (afterSecondObs, _) = spent.observe(1_200.0, later)
        val (afterSecondSpend, _) = afterSecondObs.spend(later)
        assertThat(afterSecondSpend.refund(spending)).isEqualTo(afterSecondSpend)

        // Drop without newer reading leaves nothing owed after refund.
        val droppedOnly = spent.dropOwedReminder().refund(spending)
        assertThat(droppedOnly.owedMeters).isNull()
        assertThat(droppedOnly.remindersSent).isEqualTo(0)

        // Reading before drop still leaves nothing owed after refund.
        val readingBeforeDrop = spent.observe(1_300.0, later).first.dropOwedReminder().refund(spending)
        assertThat(readingBeforeDrop.owedMeters).isNull()

        // Reading after drop earns fresh owed meters after refund.
        val readingAfterDrop = spent.dropOwedReminder().observe(1_300.0, later).first.refund(spending)
        assertThat(readingAfterDrop.owedMeters).isWithin(0.01).of(1_300.0)
        assertThat(readingAfterDrop.remindersSent).isEqualTo(0)
    }

    @Test
    fun offTrailWatchRetractReportPreservesDwell() {
        val t0 = 1_000_000L
        val (w1, _) = OffTrailWatch().observe(200.0, t0)
        val (w2, fired) = w1.observe(200.0, t0 + HikeReminderPolicy.OFF_TRAIL_DWELL_MILLIS)
        assertThat(fired).isTrue()

        val retracted = w2.retractReport()
        assertThat(retracted.isOffTrail).isTrue()
        val (_, retryFired) = retracted.observe(200.0, t0 + HikeReminderPolicy.OFF_TRAIL_DWELL_MILLIS + 10_000L)
        assertThat(retryFired).isTrue()
    }
}
