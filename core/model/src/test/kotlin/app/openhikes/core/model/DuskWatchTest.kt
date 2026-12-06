package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DuskWatchTest {
    private val now = 1_700_000_000_000L
    private val dusk = now + 2L * 3_600_000L

    @Test
    fun reportsOnceWhenFinishCrossesCivilDuskWhileDaylightRemains() {
        val watch = DuskWatch()

        val (w1, fired1) = watch.observe(
            finishAtEpochMillis = dusk - 60_000L,
            civilDuskEpochMillis = dusk,
            nowEpochMillis = now
        )
        assertThat(fired1).isFalse()

        val (w2, fired2) = w1.observe(
            finishAtEpochMillis = dusk + 15L * 60_000L,
            civilDuskEpochMillis = dusk,
            nowEpochMillis = now
        )
        assertThat(fired2).isTrue()

        // Fluctuating pace back before dusk and after again must not repeat on the same walk.
        val (w3, fired3) = w2.observe(
            finishAtEpochMillis = dusk - 10L * 60_000L,
            civilDuskEpochMillis = dusk,
            nowEpochMillis = now + 60_000L
        )
        assertThat(fired3).isFalse()

        val (_, fired4) = w3.observe(
            finishAtEpochMillis = dusk + 30L * 60_000L,
            civilDuskEpochMillis = dusk,
            nowEpochMillis = now + 120_000L
        )
        assertThat(fired4).isFalse()
    }

    @Test
    fun staysQuietAtExactBoundaryAfterDuskOrWithoutDusk() {
        val watch = DuskWatch()

        // Exact dusk crossing is not after dark.
        assertThat(watch.observe(dusk, dusk, now).second).isFalse()

        // Already at or past dusk.
        assertThat(watch.observe(dusk + 30L * 60_000L, dusk, dusk).second).isFalse()
        assertThat(watch.observe(dusk + 30L * 60_000L, dusk, dusk + 60_000L).second).isFalse()

        // Polar summer / no dusk available.
        assertThat(watch.observe(dusk + 30L * 60_000L, null, now).second).isFalse()
    }

    @Test
    fun retractReportAndResetAllowReportingAgain() {
        val (reported, fired) = DuskWatch().observe(dusk + 60_000L, dusk, now)
        assertThat(fired).isTrue()

        val retracted = reported.retractReport()
        assertThat(retracted.observe(dusk + 120_000L, dusk, now + 30_000L).second).isTrue()

        val reset = reported.reset()
        assertThat(reset.observe(dusk + 120_000L, dusk, now + 30_000L).second).isTrue()
    }
}
