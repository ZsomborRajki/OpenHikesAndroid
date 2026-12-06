package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SearchQueryPolicyTest {
    @Test
    fun startsUncommittedAndRequestsTrimmedFragment() {
        val policy = SearchQueryPolicy()

        assertThat(policy.committedQuery).isNull()
        assertThat(policy.action("Zug")).isEqualTo(SearchQueryAction.Request("Zug"))
        assertThat(policy.action("  Zugspitze  ")).isEqualTo(SearchQueryAction.Request("Zugspitze"))
        assertThat(policy.action("\nZugspitze\t")).isEqualTo(SearchQueryAction.Request("Zugspitze"))
    }

    @Test
    fun emptyingFieldCancelsAndSpendsCommit() {
        val policy = SearchQueryPolicy()
        policy.commit("Zugspitze")

        assertThat(policy.action("")).isEqualTo(SearchQueryAction.Cancel)
        assertThat(policy.committedQuery).isNull()
        assertThat(policy.action("   \n\t ")).isEqualTo(SearchQueryAction.Cancel)
        assertThat(policy.action("Zugspitze")).isEqualTo(SearchQueryAction.Request("Zugspitze"))
    }

    @Test
    fun ignoresEchoOfCommittedQueryThroughTrimmingAndRequestsNextEdit() {
        val policy = SearchQueryPolicy()
        policy.commit("  Zugspitze, Garmisch  ")

        assertThat(policy.committedQuery).isEqualTo("Zugspitze, Garmisch")
        assertThat(policy.action("Zugspitze, Garmisch")).isEqualTo(SearchQueryAction.Ignore)
        assertThat(policy.action("Zugspitze, Garmisch N")).isEqualTo(SearchQueryAction.Request("Zugspitze, Garmisch N"))
        assertThat(policy.committedQuery).isNull()
        assertThat(policy.action("Zugspitze, Garmisch")).isEqualTo(SearchQueryAction.Request("Zugspitze, Garmisch"))
    }

    @Test
    fun resetForgetsCommitAndRepeatedFragmentsStillRequest() {
        val policy = SearchQueryPolicy()
        policy.commit("Zugspitze")
        policy.reset()

        assertThat(policy.committedQuery).isNull()
        assertThat(policy.action("Zugspitze")).isEqualTo(SearchQueryAction.Request("Zugspitze"))
        assertThat(policy.action("Zugspitze")).isEqualTo(SearchQueryAction.Request("Zugspitze"))
    }
}
