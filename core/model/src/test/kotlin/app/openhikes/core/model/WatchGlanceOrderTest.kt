package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatchGlanceOrderTest {
    @Test
    fun theWatchsRecordingThenThePhonesThenAFollowThenAWaitingHike() {
        assertThat(WatchGlanceOrder.first("watch", "phone", "follow", "waiting")).isEqualTo("watch")
        assertThat(WatchGlanceOrder.first(null, "phone", "follow", "waiting")).isEqualTo("phone")
        assertThat(WatchGlanceOrder.first(null, null, "follow", "waiting")).isEqualTo("follow")
        assertThat(WatchGlanceOrder.first(null, null, null, "waiting")).isEqualTo("waiting")
        assertThat(WatchGlanceOrder.first<String>(null, null, null, null)).isNull()
    }
}
