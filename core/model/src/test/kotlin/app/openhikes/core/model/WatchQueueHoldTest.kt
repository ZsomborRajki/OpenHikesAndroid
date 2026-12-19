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
    fun aWalkHoldsThatWalkAndTheVersionsDerivedFromItAlone() {
        val hold = WatchQueueHold.Walk("a-1")

        assertThat(hold.holds("a-1")).isTrue()
        assertThat(hold.holds("${WatchWalk.derivedIdPrefix("a-1")}0123456789abcdef")).isTrue()
        assertThat(hold.holds("b")).isFalse()
        // Another walk whose id merely starts the same is not a version of this one.
        assertThat(hold.holds("a-12")).isFalse()
        assertThat(WatchQueueHold.Walk("a").holds("a-1")).isFalse()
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
