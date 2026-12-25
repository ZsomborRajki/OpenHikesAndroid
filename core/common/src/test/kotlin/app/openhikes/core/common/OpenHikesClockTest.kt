package app.openhikes.core.common

import com.google.common.truth.Truth.assertThat
import java.time.Instant
import org.junit.Test

class OpenHikesClockTest {
    @Test
    fun systemClockReturnsNonEpochInstant() {
        val clock = SystemOpenHikesClock()
        assertThat(clock.now()).isGreaterThan(Instant.EPOCH)
    }
}
