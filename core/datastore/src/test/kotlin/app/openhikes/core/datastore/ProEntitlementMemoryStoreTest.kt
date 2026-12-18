package app.openhikes.core.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProEntitlementMemoryStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun aNewInstallRemembersNothing() = runTest {
        val store = ProtoProEntitlementMemoryStore(createDataStore(backgroundScope, tempFolder.newFile("empty.pb")))

        assertThat(store.lastAnswer()).isEqualTo(RememberedProAnswer.None)
    }

    @Test
    fun playsLastAnswerSurvivesARestart() = runTest {
        val file = tempFolder.newFile("memory.pb")
        val firstProcess = CoroutineScope(coroutineContext + Job())
        ProtoProEntitlementMemoryStore(createDataStore(firstProcess, file))
            .remember(isEntitled = false, atEpochMillis = 1_000L)
        firstProcess.cancel()

        val secondProcess = CoroutineScope(coroutineContext + Job())
        val reopened = ProtoProEntitlementMemoryStore(createDataStore(secondProcess, file))
        assertThat(reopened.lastAnswer()).isEqualTo(RememberedProAnswer.NotEntitled)
        reopened.remember(isEntitled = true, atEpochMillis = 2_000L)
        secondProcess.cancel()

        val thirdProcess = CoroutineScope(coroutineContext + Job())
        val again = ProtoProEntitlementMemoryStore(createDataStore(thirdProcess, file))
        assertThat(again.lastAnswer()).isEqualTo(RememberedProAnswer.Entitled(answeredAtEpochMillis = 2_000L))
        again.remember(isEntitled = false, atEpochMillis = 3_000L)
        thirdProcess.cancel()

        val fourthProcess = ProtoProEntitlementMemoryStore(createDataStore(backgroundScope, file))
        assertThat(fourthProcess.lastAnswer()).isEqualTo(RememberedProAnswer.NotEntitled)
    }

    private fun createDataStore(scope: CoroutineScope, file: File): DataStore<ProEntitlementMemory> =
        DataStoreFactory.create(
            serializer = ProEntitlementMemorySerializer,
            scope = scope,
            produceFile = { file }
        )
}
