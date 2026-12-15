package app.openhikes.core.data

import app.openhikes.core.common.storage.RefetchableCache
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test

class DefaultMapCacheRepositoryTest {
    @Test
    fun measuresEveryCacheAsOneFigure() = runTest {
        val repository = DefaultMapCacheRepository(
            caches = setOf(RecordingCache(bytes = 40_000L), RecordingCache(bytes = 2_500L)),
            ioDispatcher = StandardTestDispatcher(testScheduler)
        )

        assertThat(repository.measure().bytes).isEqualTo(42_500L)
    }

    @Test
    fun measuresNothingWhenNoCacheIsBound() = runTest {
        val repository = DefaultMapCacheRepository(
            caches = emptySet(),
            ioDispatcher = StandardTestDispatcher(testScheduler)
        )

        assertThat(repository.measure().bytes).isEqualTo(0L)
        assertThat(repository.clear().bytes).isEqualTo(0L)
    }

    @Test
    fun clearEmptiesEveryCacheAndReportsWhatIsLeft() = runTest {
        val emptied = RecordingCache(bytes = 40_000L)
        val stubborn = RecordingCache(bytes = 2_500L, bytesAfterClear = 300L)
        val repository = DefaultMapCacheRepository(
            caches = setOf(emptied, stubborn),
            ioDispatcher = StandardTestDispatcher(testScheduler)
        )

        assertThat(repository.clear().bytes).isEqualTo(300L)
        assertThat(emptied.clears).isEqualTo(1)
        assertThat(stubborn.clears).isEqualTo(1)
    }

    @Test
    fun aCacheThatOnlyTakesSpaceHasNothingToClear() = runTest {
        val emptiedDatabase = RecordingCache(bytes = 8_192L, hasEntries = false)
        val repository = DefaultMapCacheRepository(
            caches = setOf(emptiedDatabase),
            ioDispatcher = StandardTestDispatcher(testScheduler)
        )

        assertThat(repository.measure()).isEqualTo(MapCacheUsage(bytes = 8_192L, hasClearableEntries = false))
        assertThat(repository.measure().hasClearableEntries).isFalse()
    }

    @Test
    fun anyCacheWithEntriesMakesTheWholeCacheClearable() = runTest {
        val repository = DefaultMapCacheRepository(
            caches = linkedSetOf(RecordingCache(bytes = 8_192L, hasEntries = false), RecordingCache(bytes = 400L)),
            ioDispatcher = StandardTestDispatcher(testScheduler)
        )

        assertThat(repository.measure()).isEqualTo(MapCacheUsage(bytes = 8_592L, hasClearableEntries = true))
    }

    @Test
    fun oneFailingCacheNeverStopsTheOthers() = runTest {
        val failing = RecordingCache(bytes = 9_000L, failure = IOException("Database is locked"))
        val healthy = RecordingCache(bytes = 1_000L)
        val repository = DefaultMapCacheRepository(
            caches = linkedSetOf(failing, healthy),
            ioDispatcher = StandardTestDispatcher(testScheduler)
        )

        assertThat(repository.measure().bytes).isEqualTo(1_000L)
        assertThat(repository.clear().bytes).isEqualTo(0L)
        assertThat(healthy.clears).isEqualTo(1)
    }

    private class RecordingCache(
        private var bytes: Long,
        private val bytesAfterClear: Long = 0L,
        private val failure: IOException? = null,
        private val hasEntries: Boolean? = null
    ) : RefetchableCache {
        var clears = 0
            private set

        override suspend fun byteCount(): Long {
            failure?.let { throw it }
            return bytes
        }

        override suspend fun hasEntries(): Boolean = hasEntries ?: super.hasEntries()

        override suspend fun clear() {
            clears += 1
            failure?.let { throw it }
            bytes = bytesAfterClear
        }
    }
}
