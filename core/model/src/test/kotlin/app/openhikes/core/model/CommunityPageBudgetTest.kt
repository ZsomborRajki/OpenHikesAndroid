package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CommunityPageBudgetTest {
    @Test
    fun aFullFirstPageCostsOneRequest() {
        val budget = CommunityPageBudget<Row>(limit = 3, excludedAuthorIds = emptySet()) { it.author }

        val more = budget.accept(rows("a", "b", "c"), hasMore = true)

        assertThat(more).isFalse()
        assertThat(budget.requestsMade).isEqualTo(1)
        assertThat(budget.results.map { it.id }).containsExactly("a0", "b1", "c2").inOrder()
    }

    @Test
    fun blockedAuthorsAreDroppedBeforeTheyCountAndTheNextPageFillsTheirPlaces() {
        val budget = CommunityPageBudget<Row>(limit = 3, excludedAuthorIds = setOf("blocked")) { it.author }

        assertThat(budget.accept(rows("a", "blocked", "blocked"), hasMore = true)).isTrue()
        assertThat(budget.accept(rows("b", "c", "d"), hasMore = true)).isFalse()

        assertThat(budget.requestsMade).isEqualTo(2)
        assertThat(budget.results.map { it.author }).containsExactly("a", "b", "c").inOrder()
    }

    @Test
    fun neverAsksMoreThanFourPages() {
        val budget = CommunityPageBudget<Row>(limit = 10, excludedAuthorIds = setOf("blocked")) { it.author }
        var asked = 0
        do {
            asked += 1
        } while (budget.accept(rows("blocked", "blocked"), hasMore = true))

        assertThat(asked).isEqualTo(CommunityPageBudget.MAXIMUM_REQUESTS)
        assertThat(budget.results).isEmpty()
    }

    @Test
    fun stopsWhenTheServerHasNoMore() {
        val budget = CommunityPageBudget<Row>(limit = 10, excludedAuthorIds = emptySet()) { it.author }

        assertThat(budget.accept(rows("a"), hasMore = false)).isFalse()
        assertThat(budget.results).hasSize(1)
    }

    @Test
    fun rowsWithoutAnAuthorAreKept() {
        val budget = CommunityPageBudget<Row>(limit = 2, excludedAuthorIds = setOf("blocked")) { it.author }

        budget.accept(listOf(Row("x", null), Row("y", "blocked")), hasMore = false)

        assertThat(budget.results.map { it.id }).containsExactly("x")
    }

    private data class Row(val id: String, val author: String?)

    private fun rows(vararg authors: String) = authors.mapIndexed { index, author -> Row("$author$index", author) }
}
