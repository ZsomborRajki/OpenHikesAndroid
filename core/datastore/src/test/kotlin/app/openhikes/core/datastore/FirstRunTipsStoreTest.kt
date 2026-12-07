package app.openhikes.core.datastore

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.FirstRunTipsStorageSnapshot
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FirstRunTipsStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun emptyStoreReturnsEmptySnapshot() = runTest {
        val store = ProtoFirstRunTipsStore(createDataStore(backgroundScope, tempFolder.newFile("tips_empty.pb")))

        val snapshot = store.readSnapshot()

        assertThat(snapshot).isEqualTo(FirstRunTipsStorageSnapshot())
        assertThat(snapshot.retiredTips).isEmpty()
        assertThat(snapshot.isNewHiker).isFalse()
    }

    @Test
    fun persistsRetiredTipsAndNewHikerFlagAcrossStoreReloads() = runTest {
        val file = tempFolder.newFile("tips_persist.pb")
        val writerScope = CoroutineScope(coroutineContext + Job())
        val firstStore = ProtoFirstRunTipsStore(createDataStore(writerScope, file))

        val afterRetire = firstStore.retireTips(setOf(FirstRunTip.OFFLINE_MAPS, FirstRunTip.COMMUNITY_TAB))
        assertThat(afterRetire.retiredTips).containsExactly(FirstRunTip.OFFLINE_MAPS, FirstRunTip.COMMUNITY_TAB)
        assertThat(afterRetire.isNewHiker).isFalse()

        val afterNewHiker = firstStore.markNewHiker(retireTip = FirstRunTip.RECORD_HIKE)
        assertThat(afterNewHiker.isNewHiker).isTrue()
        assertThat(afterNewHiker.retiredTips).containsExactly(
            FirstRunTip.OFFLINE_MAPS,
            FirstRunTip.COMMUNITY_TAB,
            FirstRunTip.RECORD_HIKE
        )
        writerScope.cancel()

        val reloaded = ProtoFirstRunTipsStore(createDataStore(backgroundScope, file)).readSnapshot()
        assertThat(reloaded.isNewHiker).isTrue()
        assertThat(reloaded.retiredTips).containsExactly(
            FirstRunTip.OFFLINE_MAPS,
            FirstRunTip.COMMUNITY_TAB,
            FirstRunTip.RECORD_HIKE
        )
        assertThat(reloaded.retiredTipIds).containsExactly(
            "map-modes-offline-maps",
            "community-tab",
            "record-hike"
        )
    }

    @Test(expected = CorruptionException::class)
    fun serializerThrowsCorruptionExceptionOnMalformedBytes() = runTest {
        FirstRunTipsSerializer.readFrom(ByteArrayInputStream(byteArrayOf(0x00, 0x7F, 0xFF.toByte())))
    }

    @Test(expected = IOException::class)
    fun propagatesIoExceptionSoRepositoryCanDisableTipsOnStoreFailure() = runTest {
        val failingDataStore = object : DataStore<FirstRunTipsPreferences> {
            override val data: Flow<FirstRunTipsPreferences> = flow {
                throw IOException("Simulated tips read error")
            }

            override suspend fun updateData(
                transform: suspend (t: FirstRunTipsPreferences) -> FirstRunTipsPreferences
            ): FirstRunTipsPreferences = throw IOException("Simulated tips write error")
        }
        val store = ProtoFirstRunTipsStore(failingDataStore)

        store.readSnapshot()
    }

    private fun createDataStore(scope: CoroutineScope, file: File): DataStore<FirstRunTipsPreferences> =
        DataStoreFactory.create(
            serializer = FirstRunTipsSerializer,
            scope = scope,
            produceFile = { file }
        )
}
