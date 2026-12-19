package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatchQueueHoldTest {
    @Test
    fun everythingHoldsEveryWalkAndNothingHoldsNone() {
        assertThat(WatchQueueHold.Everything.holds("a")).isTrue()
        assertThat(WatchQueueHold.None.holds("a")).isFalse()
    }

    @Test
    fun aWalkHoldsThatWalkAlone() {
        val hold = WatchQueueHold.Walk("a")

        assertThat(hold.holds("a")).isTrue()
        assertThat(hold.holds("b")).isFalse()
    }

    @Test
    fun aRoundRunsAgainOnlyWhenAHeldWalkIsLetGo() {
        assertThat(WatchQueueHold.Everything.releases(WatchQueueHold.Walk("a"))).isTrue()
        assertThat(WatchQueueHold.Everything.releases(WatchQueueHold.Everything)).isFalse()
        assertThat(WatchQueueHold.Walk("a").releases(WatchQueueHold.None)).isTrue()
        assertThat(WatchQueueHold.Walk("a").releases(WatchQueueHold.Walk("b"))).isTrue()
        assertThat(WatchQueueHold.Walk("a").releases(WatchQueueHold.Walk("a"))).isFalse()
        assertThat(WatchQueueHold.Walk("a").releases(WatchQueueHold.Everything)).isFalse()
        assertThat(WatchQueueHold.None.releases(WatchQueueHold.Walk("a"))).isFalse()
    }
}
