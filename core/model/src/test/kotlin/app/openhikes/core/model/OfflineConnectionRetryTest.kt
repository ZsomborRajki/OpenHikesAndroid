package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OfflineConnectionRetryTest {
    @Test
    fun errorsInARowWaitTwiceAsLongEachTimeAndTheSixthFails() {
        val planned = generateSequence(next(previous = null, writtenBytes = 1_000L)) {
            next(previous = it, writtenBytes = 1_000L)
        }.take(100).toList()

        assertThat(planned.map { it.count }).containsExactly(1, 2, 3, 4, 5).inOrder()
        assertThat(planned.map { it.delayMillis })
            .containsExactly(30_000L, 60_000L, 120_000L, 240_000L, 480_000L)
            .inOrder()
        assertThat(planned.map { it.sinceBytes }.distinct()).containsExactly(1_000L)
    }

    @Test
    fun theCountBeginsAgainOnceEnoughCameDownSinceItBegan() {
        val fourth = OfflineConnectionRetry(count = 4, sinceBytes = 1_000L, delayMillis = 240_000L)

        val short = next(fourth, 1_000L + OfflineConnectionRetry.PROGRESS_BYTES - 1L)
        assertThat(short).isEqualTo(
            OfflineConnectionRetry(
                count = 5,
                sinceBytes = 1_000L,
                delayMillis = 480_000L,
                NOW + 480_000L
            )
        )

        val enough = 1_000L + OfflineConnectionRetry.PROGRESS_BYTES
        assertThat(next(fourth, enough))
            .isEqualTo(OfflineConnectionRetry(count = 1, sinceBytes = enough, delayMillis = 30_000L, NOW + 30_000L))
    }

    @Test
    fun smallStepsAddUpToProgress() {
        val step = OfflineConnectionRetry.PROGRESS_BYTES / 4L
        var written = 0L
        var retry = next(previous = null, writtenBytes = written)
        val counts = List(12) {
            written += step
            retry = next(retry, written)
            retry?.count
        }

        assertThat(counts).containsExactly(2, 3, 4, 1, 2, 3, 4, 1, 2, 3, 4, 1).inOrder()
    }

    @Test
    fun aConnectionCutAfterEveryByteDoesNotKeepADownloadGoing() {
        var written = 0L
        var retry = next(previous = null, writtenBytes = written)
        var tries = 0
        while (retry != null) {
            tries++
            written++
            retry = next(retry, written)
        }

        assertThat(tries).isEqualTo(OfflineConnectionRetry.MAX_RETRIES)
    }

    @Test
    fun aServersWaitIsNeverCutShortAndOneOfMoreThanSixHoursFails() {
        assertThat(next(null, 0L, serverWaitMillis = 5_000L)?.delayMillis).isEqualTo(30_000L)
        assertThat(next(null, 0L, serverWaitMillis = 3_600_000L)?.delayMillis)
            .isEqualTo(3_600_000L)
        val longest = OfflineConnectionRetry.MAX_SERVER_WAIT_MILLIS
        assertThat(next(null, 0L, serverWaitMillis = longest)?.delayMillis).isEqualTo(longest)
        assertThat(next(null, 0L, serverWaitMillis = longest + 1L)).isNull()
    }

    @Test
    fun whatIsLeftOfAWaitIsNeverMoreThanTheWaitWhateverTheClockIsSetTo() {
        val retry = checkNotNull(next(previous = null, writtenBytes = 0L, serverWaitMillis = 7_200_000L))

        assertThat(retry.remainingMillis(NOW)).isEqualTo(7_200_000L)
        assertThat(retry.remainingMillis(NOW + 7_000_000L)).isEqualTo(200_000L)
        assertThat(retry.remainingMillis(NOW + 7_200_000L)).isEqualTo(0L)
        assertThat(retry.remainingMillis(NOW + YEAR)).isEqualTo(0L)
        assertThat(retry.remainingMillis(NOW - YEAR)).isEqualTo(7_200_000L)
        assertThat(retry.begun().remainingMillis(NOW)).isEqualTo(0L)
        assertThat(retry.begun().count).isEqualTo(1)
    }

    private fun next(
        previous: OfflineConnectionRetry?,
        writtenBytes: Long,
        serverWaitMillis: Long? = null
    ): OfflineConnectionRetry? = OfflineConnectionRetry.next(previous, writtenBytes, NOW, serverWaitMillis)

    private companion object {
        const val NOW = 1_795_000_000_000L
        const val YEAR = 365L * 24L * 3_600_000L
    }
}
