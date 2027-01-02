package app.openhikes.core.datastore

import androidx.datastore.core.DataStoreFactory
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProtoWatchTrailStampStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun theLastStampIsKeptBesideTheSettings() = runTest {
        val file = tempFolder.newFile()
        val prefs = DataStoreFactory.create(UserPreferencesSerializer, scope = backgroundScope) { file }
        prefs.updateData { it.copy { keepScreenAwake = true } }

        assertThat(ProtoWatchTrailStampStore(prefs).update { last -> last + 5L }).isEqualTo(5L)

        assertThat(ProtoWatchTrailStampStore(prefs).update { last -> last + 1L }).isEqualTo(6L)
        val stored = file.inputStream().use { UserPreferencesSerializer.readFrom(it) }
        assertThat(stored).isEqualTo(prefs.data.first())
        assertThat(stored.watchTrailLastStampMillis).isEqualTo(6L)
        assertThat(stored.keepScreenAwake).isTrue()
    }
}
