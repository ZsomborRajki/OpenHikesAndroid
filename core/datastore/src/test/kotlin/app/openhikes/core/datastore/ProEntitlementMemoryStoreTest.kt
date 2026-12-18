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

        assertThat(store.remembersNotEntitled()).isFalse()
    }

    @Test
    fun theNegativeAnswerSurvivesAndAPositiveOneClearsIt() = runTest {
        val file = tempFolder.newFile("memory.pb")
        val firstProcess = CoroutineScope(coroutineContext + Job())
        ProtoProEntitlementMemoryStore(createDataStore(firstProcess, file)).remember(isEntitled = false)
        firstProcess.cancel()

        val secondProcess = CoroutineScope(coroutineContext + Job())
        val reopened = ProtoProEntitlementMemoryStore(createDataStore(secondProcess, file))
        assertThat(reopened.remembersNotEntitled()).isTrue()
        reopened.remember(isEntitled = true)
        secondProcess.cancel()

        val thirdProcess = ProtoProEntitlementMemoryStore(createDataStore(backgroundScope, file))
        assertThat(thirdProcess.remembersNotEntitled()).isFalse()
    }

    private fun createDataStore(scope: CoroutineScope, file: File): DataStore<ProEntitlementMemory> =
        DataStoreFactory.create(
            serializer = ProEntitlementMemorySerializer,
            scope = scope,
            produceFile = { file }
        )
}
