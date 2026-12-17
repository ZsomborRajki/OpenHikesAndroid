package app.openhikes.core.location

import com.google.common.truth.Truth.assertThat
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Test

class EngineInitHandoffTest {
    private val delivered = Collections.synchronizedList(mutableListOf<Int>())
    private val handoff = EngineInitHandoff { status -> delivered += status }

    @Test
    fun statusReportedDuringConstructionIsDeliveredOnceConstructed() {
        handoff.deliver(-1)
        assertThat(delivered).isEmpty()

        handoff.markConstructed()

        assertThat(delivered).containsExactly(-1)
    }

    @Test
    fun statusReportedAfterConstructionIsDeliveredImmediately() {
        handoff.markConstructed()

        handoff.deliver(0)

        assertThat(delivered).containsExactly(0)
    }

    @Test
    fun statusFromAnotherThreadRacingConstructionIsNeverLost() {
        repeat(RACE_ROUNDS) {
            val sink = Collections.synchronizedList(mutableListOf<Int>())
            val racing = EngineInitHandoff { status -> sink += status }
            val start = CountDownLatch(1)
            val callback = thread {
                start.await()
                racing.deliver(0)
            }
            start.countDown()
            racing.markConstructed()
            callback.join(TimeUnit.SECONDS.toMillis(5))

            assertThat(sink).containsExactly(0)
        }
    }

    private companion object {
        const val RACE_ROUNDS = 200
    }
}
