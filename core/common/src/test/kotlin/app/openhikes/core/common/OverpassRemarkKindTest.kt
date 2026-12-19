package app.openhikes.core.common

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OverpassRemarkKindTest {
    @Test
    fun classifiesExplicitQuotaRemarksAsQuotaRefused() {
        val remarks = listOf(
            "runtime error: open64: 0 Success /osm3s Dispatcher_Client::request_read_and_idx::rate_limited",
            "Too many requests from this client",
            "Rate limit exceeded",
            "Quota exhausted for this address"
        )
        for (remark in remarks) {
            assertThat(OverpassRemarkKind.classify(remark)).isEqualTo(OverpassRemarkKind.QUOTA_REFUSED)
        }
    }

    @Test
    fun classifiesTimedOutMemoryAndBusyRemarksAsBusyOrAborted() {
        val remarks = listOf(
            "runtime error: Query timed out in \"query\" at line 1 after 25 seconds.",
            "runtime error: Query run out of memory in \"query\" at line 1 using about 512 MB of RAM.",
            "runtime error: open64: 0 Success Dispatcher_Client::request_read_and_idx::timeout",
            "Server is busy right now"
        )
        for (remark in remarks) {
            assertThat(OverpassRemarkKind.classify(remark)).isEqualTo(OverpassRemarkKind.BUSY_OR_ABORTED)
        }
    }

    @Test
    fun classifiesNonLoadRemarksAsOtherWithoutFalsePositivesOnRateSubstring() {
        val remarks = listOf(
            "error: parse error: unexpected token",
            "Could not generate output for separate filter"
        )
        for (remark in remarks) {
            assertThat(OverpassRemarkKind.classify(remark)).isEqualTo(OverpassRemarkKind.OTHER)
        }
    }
}
