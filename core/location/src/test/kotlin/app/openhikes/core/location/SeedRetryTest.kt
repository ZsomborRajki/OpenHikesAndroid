package app.openhikes.core.location

import app.openhikes.core.model.RecordingSeed
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The seed can be a long trail's worth of points, and the recorder lives as long as the app. */
class SeedRetryTest {
    private val retry = SeedRetry()

    @Test
    fun aSeedLetGoOfIsHeldNoLonger() {
        retry.keep(seedOf(1L), retry.markAsked())
        assertThat(retry.seed).isNotNull()

        retry.letGo()

        assertThat(retry.seed).isNull()
    }

    @Test
    fun aStartThatFailsAfterItsScreenLetGoStoresNothing() {
        val askedAt = retry.markAsked()
        retry.letGo()

        retry.keep(seedOf(1L), askedAt)

        assertThat(retry.seed).isNull()
    }

    @Test
    fun aLateFailureOfAnOlderStartLeavesTheNewerSeedAlone() {
        val older = retry.markAsked()
        retry.letGo()
        val newer = seedOf(2L)
        retry.keep(newer, retry.markAsked())

        retry.keep(seedOf(1L), older)

        assertThat(retry.seed).isEqualTo(newer)
    }

    private fun seedOf(startedAtEpochMillis: Long) =
        RecordingSeed(startedAtEpochMillis = startedAtEpochMillis, points = emptyList())
}
