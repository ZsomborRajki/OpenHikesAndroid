package app.openhikes.core.datastore

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStoreFactory
import app.openhikes.core.model.BlockedHiker
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CommunityBlockListDataSourceTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun keepsBlocksNewestFirstAcrossReloadsAndKeepsTheFirstBlockOfAHiker() = runTest {
        val file = File(tempFolder.root, "block_list.pb")
        val writerScope = CoroutineScope(coroutineContext + Job())
        val writer = CommunityBlockListDataSource(dataStore(writerScope, file))

        writer.block(BlockedHiker("_anna", "Anna", blockedAtEpochMillis = 100L))
        writer.block(BlockedHiker("_jonas", "", blockedAtEpochMillis = 200L))
        writer.block(BlockedHiker("_anna", "Anna again", blockedAtEpochMillis = 300L))
        writerScope.cancel()

        val reloaded = CommunityBlockListDataSource(dataStore(backgroundScope, file)).hikers.first()
        assertThat(reloaded).containsExactly(
            BlockedHiker("_jonas", "", 200L),
            BlockedHiker("_anna", "Anna", 100L)
        ).inOrder()
    }

    @Test
    fun unblocksOneOrEveryone() = runTest {
        val source = CommunityBlockListDataSource(dataStore(backgroundScope, File(tempFolder.root, "unblock.pb")))
        source.block(BlockedHiker("_anna", "Anna", 100L))
        source.block(BlockedHiker("_jonas", "Jonas", 200L))
        source.block(BlockedHiker("_mia", "Mia", 300L))

        source.unblock("_jonas")
        assertThat(source.hikers.first().map { it.authorId }).containsExactly("_mia", "_anna").inOrder()

        source.unblockAll()
        assertThat(source.hikers.first()).isEmpty()
    }

    @Test
    fun anUnreadableFileIsACorruptionTheStoreCanReplace() = runTest {
        val error = runCatching {
            CommunityBlockListSerializer.readFrom(ByteArrayInputStream(byteArrayOf(0x0A, 0x7F, 0x01)))
        }.exceptionOrNull()

        assertThat(error).isInstanceOf(CorruptionException::class.java)
    }

    private fun dataStore(scope: CoroutineScope, file: File) = DataStoreFactory.create(
        serializer = CommunityBlockListSerializer,
        scope = scope,
        produceFile = { file }
    )
}
