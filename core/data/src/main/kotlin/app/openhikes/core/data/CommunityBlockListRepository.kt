package app.openhikes.core.data

import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.datastore.CommunityBlockListDataSource
import app.openhikes.core.model.BlockedHiker
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * The hikers whose published hikes and photos this device no longer shows, as the iOS app's
 * `CommunityBlockList` keeps them: on this device only, never sent anywhere, and keyed on the
 * account a hike was published from, never on the name typed beside it. Blocking someone is not a
 * report and takes nothing down; it can be undone in Settings.
 */
interface CommunityBlockListRepository {
    /** The blocked hikers, most recently blocked first; empty when the list cannot be read. */
    val blockedHikers: Flow<List<BlockedHiker>>

    /** The ids of everyone blocked now, for a request to leave out. */
    suspend fun blockedAuthorIds(): Set<String>

    /** Blocks the hiker published as [authorId], remembering [name] so the block can be found again. */
    suspend fun block(authorId: String, name: String): Boolean

    suspend fun unblock(authorId: String)

    suspend fun unblockAll()
}

/**
 * Proto DataStore-backed [CommunityBlockListRepository]. A list that cannot be read lists no one,
 * which shows a blocked hiker's hikes again rather than hiding everyone's.
 */
@Singleton
internal class DataStoreCommunityBlockListRepository @Inject constructor(
    private val dataSource: CommunityBlockListDataSource,
    private val clock: OpenHikesClock,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : CommunityBlockListRepository {
    override val blockedHikers: Flow<List<BlockedHiker>> = dataSource.hikers
        .catch { error -> if (error is IOException) emit(emptyList()) else throw error }

    override suspend fun blockedAuthorIds(): Set<String> = blockedHikers.first().mapTo(HashSet()) { it.authorId }

    override suspend fun block(authorId: String, name: String): Boolean = withContext(ioDispatcher) {
        val id = authorId.trim()
        if (id.isEmpty()) return@withContext false
        try {
            dataSource.block(BlockedHiker(authorId = id, name = name, blockedAtEpochMillis = clock.nowEpochMillis()))
            true
        } catch (_: IOException) {
            false
        }
    }

    override suspend fun unblock(authorId: String) {
        withContext(ioDispatcher) {
            try {
                dataSource.unblock(authorId)
            } catch (_: IOException) {
                // The block stays, and the row with it, so the hiker can try again.
            }
        }
    }

    override suspend fun unblockAll() {
        withContext(ioDispatcher) {
            try {
                dataSource.unblockAll()
            } catch (_: IOException) {
                // As above: nothing changed, and the list still says so.
            }
        }
    }
}
