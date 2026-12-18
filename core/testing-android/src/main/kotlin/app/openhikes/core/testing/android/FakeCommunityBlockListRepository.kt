package app.openhikes.core.testing.android

import app.openhikes.core.data.CommunityBlockListRepository
import app.openhikes.core.model.BlockedHiker
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * In-memory [CommunityBlockListRepository] for ViewModel and Compose tests, newest block first as
 * the real one lists them. [failsWrites] answers as a full disk does: nothing changes.
 */
class FakeCommunityBlockListRepository(initial: List<BlockedHiker> = emptyList()) : CommunityBlockListRepository {
    private val hikers = MutableStateFlow(initial.sortedByDescending { it.blockedAtEpochMillis })
    private var nextBlockedAt = (initial.maxOfOrNull { it.blockedAtEpochMillis } ?: 0L) + 1L

    var failsWrites: Boolean = false

    override val blockedHikers: Flow<List<BlockedHiker>> = hikers

    val current: List<BlockedHiker>
        get() = hikers.value

    override suspend fun blockedAuthorIds(): Set<String> = hikers.value.mapTo(HashSet()) { it.authorId }

    override suspend fun block(authorId: String, name: String): Boolean {
        if (failsWrites || authorId.isBlank()) return false
        hikers.update { list ->
            if (list.any { it.authorId == authorId }) {
                list
            } else {
                listOf(BlockedHiker(authorId, name, nextBlockedAt++)) + list
            }
        }
        return true
    }

    override suspend fun unblock(authorId: String) {
        if (failsWrites) return
        hikers.update { list -> list.filterNot { it.authorId == authorId } }
    }

    override suspend fun unblockAll() {
        if (failsWrites) return
        hikers.value = emptyList()
    }
}
