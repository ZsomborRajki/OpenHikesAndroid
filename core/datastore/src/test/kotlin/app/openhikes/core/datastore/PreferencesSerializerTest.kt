package app.openhikes.core.datastore

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import app.cash.turbine.test
import app.openhikes.core.datastore.di.DataStoreModule
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PreferencesSerializerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val serializers = listOf(
        UserPreferencesSerializer,
        MapViewpointSerializer,
        ArmedTrailSerializer,
        FirstRunTipsSerializer
    )

    @Test
    fun firstReadFailureIsPropagatedByEverySerializer() = runTest {
        serializers.forEach { serializer ->
            val input = InterruptedRead()
            val failure = runCatching { serializer.readFrom(input) }.exceptionOrNull()
            assertThat(failure).isSameInstanceAs(input.failure)
        }
    }

    @Test
    fun malformedBytesStillSignalCorruption() = runTest {
        serializers.forEach { serializer ->
            val truncated = byteArrayOf(0x08).inputStream()
            val failure = runCatching { serializer.readFrom(truncated) }.exceptionOrNull()
            assertThat(failure).isInstanceOf(CorruptionException::class.java)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun failureAfterValidPrefixLeavesTheOriginalFileForTheNextRead() = runTest {
        val prefix = userPreferences { keepScreenAwake = true }
        val original = prefix.copy { commonsPhotosEnabled = true }
        val file = tempFolder.newFile("preferences.pb")
        file.writeBytes(original.toByteArray())
        var interrupted = true
        val serializer = object : Serializer<UserPreferences> by UserPreferencesSerializer {
            override suspend fun readFrom(input: InputStream): UserPreferences {
                val stream = if (interrupted) InterruptedRead(input, prefix.serializedSize) else input
                return UserPreferencesSerializer.readFrom(stream)
            }
        }
        val store = DataStoreFactory.create(
            serializer = serializer,
            corruptionHandler = DataStoreModule.userPreferencesCorruptionHandler(TestClock()),
            scope = backgroundScope,
            produceFile = { file }
        )

        val failure = runCatching { store.data.first() }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IOException::class.java)
        assertThat(failure).isNotInstanceOf(CorruptionException::class.java)
        assertThat(file.readBytes()).isEqualTo(original.toByteArray())

        OpenHikesPreferencesDataSource(store, TestClock()).userSettings.test {
            assertThat(awaitItem().commonsPhotosEnabled).isFalse()
            interrupted = false
            advanceTimeBy(1_000)
            runCurrent()
            val recovered = awaitItem()
            assertThat(recovered.keepScreenAwake).isTrue()
            assertThat(recovered.commonsPhotosEnabled).isTrue()
        }
        assertThat(store.data.first()).isEqualTo(original)
    }

    private class InterruptedRead(
        private val source: InputStream = byteArrayOf().inputStream(),
        private var remaining: Int = 0
    ) : InputStream() {
        val failure = IOException("Storage unavailable")

        override fun read(): Int {
            if (remaining == 0) throw failure
            remaining--
            return source.read()
        }
    }
}
