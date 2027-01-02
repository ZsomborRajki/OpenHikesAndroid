package app.openhikes.core.data

import android.system.ErrnoException
import android.system.OsConstants
import app.openhikes.core.common.offline.OfflineCountryDigest
import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineConnectionRetry
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryDownload
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineCountryManifest
import app.openhikes.core.model.OfflineDownloadFailure
import app.openhikes.core.model.OfflineDownloadPhase
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.OfflineConnectionException
import app.openhikes.core.network.OfflineCountryServer
import app.openhikes.core.network.OfflineFileTransferStatus
import app.openhikes.core.network.TileNetworkPolicy
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class OfflineCountryDownloadExecutorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun policyChangeMidDownloadCancelsTransferPreservesPartialAndPausesWithoutConnectionFailure() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val payload = ByteArray(128) { it.toByte() }
        val firstChunk = payload.copyOfRange(0, 32)
        val country = sampleCountry(payload)
        val store = OfflineCountryStore(File(tempFolder.root, "OfflineCountries"))
        val policy = MutablePolicy(TileNetworkConditions(isOnline = true, isMetered = false))
        val chunkWritten = CompletableDeferred<Unit>()
        var transferCancelled = false

        val server = object : OfflineCountryServer {
            override suspend fun fetchManifest(): OfflineCountryManifest = OfflineCountryManifest(1, listOf(country))
            override fun fileUrl(file: OfflineCountryFile): String = "https://example.invalid/${file.path}"
            override suspend fun downloadFile(
                file: OfflineCountryFile,
                partialFile: File,
                destinationFile: File,
                maxBytesToTransfer: Long?,
                shouldContinue: () -> Boolean,
                onProgress: (Long) -> Unit
            ): OfflineFileTransferStatus {
                partialFile.parentFile?.mkdirs()
                partialFile.writeBytes(firstChunk)
                onProgress(firstChunk.size.toLong())
                chunkWritten.complete(Unit)
                try {
                    awaitCancellation()
                } catch (cancelled: CancellationException) {
                    transferCancelled = true
                    throw cancelled
                }
            }
        }

        val callbacks = RecordingCallbacks(initialDownload(country))
        val executor = OfflineCountryDownloadExecutor(store, server, policy, TestClock(100_000L), dispatcher)

        val resultDeferred = async { executor.execute("AT", callbacks) }
        chunkWritten.await()
        policy.update(TileNetworkConditions(isOnline = true, isMetered = true))

        assertThat(resultDeferred.await()).isEqualTo(OfflineDownloadExecutionResult.RETRY_LATER)
        assertThat(transferCancelled).isTrue()
        assertThat(store.partialFileFor(country.files.single()).readBytes()).isEqualTo(firstChunk)
        assertThat(callbacks.download.phase).isEqualTo(OfflineDownloadPhase.WAITING_FOR_WIFI)
        assertThat(callbacks.download.writtenBytes).isEqualTo(firstChunk.size.toLong())
        assertThat(callbacks.failures).isEmpty()
    }

    @Test
    fun callerCancellationMidDownloadPropagatesCancellationPreservesPartialWithoutConnectionFailure() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val payload = ByteArray(128) { it.toByte() }
        val firstChunk = payload.copyOfRange(0, 32)
        val country = sampleCountry(payload)
        val store = OfflineCountryStore(File(tempFolder.root, "OfflineCountries"))
        val policy = MutablePolicy(TileNetworkConditions(isOnline = true, isMetered = false))
        val chunkWritten = CompletableDeferred<Unit>()
        var transferCancelled = false

        val server = object : OfflineCountryServer {
            override suspend fun fetchManifest(): OfflineCountryManifest = OfflineCountryManifest(1, listOf(country))
            override fun fileUrl(file: OfflineCountryFile): String = "https://example.invalid/${file.path}"
            override suspend fun downloadFile(
                file: OfflineCountryFile,
                partialFile: File,
                destinationFile: File,
                maxBytesToTransfer: Long?,
                shouldContinue: () -> Boolean,
                onProgress: (Long) -> Unit
            ): OfflineFileTransferStatus {
                partialFile.parentFile?.mkdirs()
                partialFile.writeBytes(firstChunk)
                onProgress(firstChunk.size.toLong())
                chunkWritten.complete(Unit)
                try {
                    awaitCancellation()
                } catch (cancelled: CancellationException) {
                    transferCancelled = true
                    throw cancelled
                }
            }
        }

        val callbacks = RecordingCallbacks(initialDownload(country))
        val executor = OfflineCountryDownloadExecutor(store, server, policy, TestClock(100_000L), dispatcher)

        val resultDeferred = async { executor.execute("AT", callbacks) }
        chunkWritten.await()
        resultDeferred.cancel()

        val failure = runCatching { resultDeferred.await() }.exceptionOrNull()
        assertThat(failure).isInstanceOf(CancellationException::class.java)
        assertThat(transferCancelled).isTrue()
        assertThat(store.partialFileFor(country.files.single()).readBytes()).isEqualTo(firstChunk)
        assertThat(callbacks.failures).isEmpty()
        assertThat(callbacks.download.phase).isEqualTo(OfflineDownloadPhase.WAITING_FOR_WIFI)
        assertThat(callbacks.download.writtenBytes).isEqualTo(firstChunk.size.toLong())
    }

    @Test
    fun aWriteThatFindsNoRoomFailsForSpaceAndEveryOtherErrorAsBefore() = runTest {
        val full = OfflineDownloadExecutionResult.FAILED to OfflineDownloadFailure.SPACE
        val failed = OfflineDownloadExecutionResult.FAILED to OfflineDownloadFailure.CONNECTION
        val outcomes = mapOf(
            writeError(OsConstants.ENOSPC) to full,
            writeError(OsConstants.EDQUOT) to full,
            writeError(OsConstants.EIO) to failed,
            writeError(OsConstants.EACCES) to failed,
            IOException("Unexpected status 404") to failed,
            OfflineConnectionException("Broken off", IOException("Connection reset")) to
                (OfflineDownloadExecutionResult.RETRY_CONNECTION to null)
        )
        for ((error, outcome) in outcomes) {
            val phone = Phone(StandardTestDispatcher(testScheduler))
            phone.server.error = error

            val result = phone.executor.execute("AT", phone.callbacks)

            assertWithMessage("$error").that(result to phone.callbacks.failures.singleOrNull()).isEqualTo(outcome)
            assertThat(phone.callbacks.download.writtenBytes).isEqualTo(CHUNK_BYTES)
            assertThat(phone.partial.length()).isEqualTo(CHUNK_BYTES)
        }
    }

    @Test
    fun aPhoneThatIsFullAsItLosesWifiIsStillFull() = runTest {
        val phone = Phone(StandardTestDispatcher(testScheduler))
        phone.server.error = writeError(OsConstants.ENOSPC)
        phone.server.onError = { phone.policy.update(TileNetworkConditions(isOnline = false)) }

        assertThat(phone.executor.execute("AT", phone.callbacks)).isEqualTo(OfflineDownloadExecutionResult.FAILED)
        assertThat(phone.callbacks.failures).containsExactly(OfflineDownloadFailure.SPACE)
    }

    @Test
    fun aRunTransfersNothingOnceTheRestNoLongerFits() = runTest {
        val phone = Phone(StandardTestDispatcher(testScheduler))
        assertThat(phone.executor.execute("AT", phone.callbacks))
            .isEqualTo(OfflineDownloadExecutionResult.CONTINUE_SLICE)
        val leastFree = 128L - CHUNK_BYTES + OfflineCountryStore.SPARE_BYTES_UNDER_WAY

        phone.freeBytes = leastFree - 1L
        assertThat(phone.executor.execute("AT", phone.callbacks)).isEqualTo(OfflineDownloadExecutionResult.FAILED)
        assertThat(phone.callbacks.failures).containsExactly(OfflineDownloadFailure.SPACE)
        assertThat(phone.callbacks.download.writtenBytes).isEqualTo(CHUNK_BYTES)
        assertThat(phone.partial.length()).isEqualTo(CHUNK_BYTES)
        assertThat(phone.server.transferCount).isEqualTo(1)

        phone.freeBytes = leastFree
        assertThat(phone.executor.execute("AT", phone.callbacks))
            .isEqualTo(OfflineDownloadExecutionResult.CONTINUE_SLICE)
        assertThat(phone.partial.length()).isEqualTo(2 * CHUNK_BYTES)
    }

    @Test
    fun aDownloadThatIsAllOnTheDiskNeedsNoMoreRoom() = runTest {
        val phone = Phone(StandardTestDispatcher(testScheduler))
        phone.store.prepare()
        phone.partial.writeBytes(ByteArray(128))
        phone.freeBytes = 0L

        phone.executor.execute("AT", phone.callbacks)

        assertThat(phone.server.transferCount).isEqualTo(1)
        assertThat(phone.callbacks.failures).doesNotContain(OfflineDownloadFailure.SPACE)
    }

    @Test
    fun aClockSetBackDoesNotStopTheProgressShown() = runTest {
        val phone = Phone(StandardTestDispatcher(testScheduler))
        val shown = mutableListOf<Long>()
        phone.server.onChunk = { onProgress ->
            phone.clock.set(phone.clock.now().minus(Duration.ofDays(1)))
            phone.clock.advanceBy(Duration.ofMillis(OfflineCountryDownloadExecutor.PROGRESS_THROTTLE_MILLIS))
            onProgress(CHUNK_BYTES + 1L)
            shown += phone.callbacks.download.writtenBytes
        }

        phone.executor.execute("AT", phone.callbacks)

        assertThat(shown).containsExactly(CHUNK_BYTES + 1L)
    }

    /** What Android's file streams throw: the errno is in the cause. */
    private fun writeError(errno: Int) = IOException("write failed", ErrnoException("write", errno))

    /** A phone downloading [country], whose [server] sends one chunk and then ends as the test says. */
    private inner class Phone(dispatcher: CoroutineDispatcher) {
        val country = sampleCountry(ByteArray(128) { it.toByte() })
        var freeBytes = Long.MAX_VALUE
        val store = OfflineCountryStore(tempFolder.newFolder(), usableBytes = { freeBytes })
        val policy = MutablePolicy(TileNetworkConditions(isOnline = true, isMetered = false))
        val server = OneChunkServer()
        val callbacks = RecordingCallbacks(initialDownload(country))
        val clock = TestClock(100_000L)
        val executor = OfflineCountryDownloadExecutor(store, server, policy, clock, dispatcher)
        val partial = store.partialFileFor(country.files.single())
    }

    private class OneChunkServer : OfflineCountryServer {
        var error: IOException? = null
        var onError: () -> Unit = {}

        /** Runs once the chunk is reported, with what reports more. */
        var onChunk: (onProgress: (Long) -> Unit) -> Unit = {}
        var transferCount = 0
            private set

        override suspend fun fetchManifest(): OfflineCountryManifest = throw IOException("Not asked for")
        override fun fileUrl(file: OfflineCountryFile): String = throw IOException("Not asked for")
        override suspend fun downloadFile(
            file: OfflineCountryFile,
            partialFile: File,
            destinationFile: File,
            maxBytesToTransfer: Long?,
            shouldContinue: () -> Boolean,
            onProgress: (Long) -> Unit
        ): OfflineFileTransferStatus {
            transferCount++
            partialFile.parentFile?.mkdirs()
            partialFile.appendBytes(ByteArray(CHUNK_BYTES.toInt()))
            onProgress(partialFile.length())
            onChunk(onProgress)
            error?.let {
                onError()
                throw it
            }
            return OfflineFileTransferStatus.PARTIAL_SLICE
        }
    }

    private fun sampleCountry(payload: ByteArray): OfflineCountry = OfflineCountry(
        id = "AT",
        build = "20261117",
        schema = 4,
        bounds = OfflineBounds(west = 9.5, south = 46.4, east = 17.2, north = 49.0),
        files = listOf(
            OfflineCountryFile(
                role = OfflineFileRole.BASEMAP,
                path = "countries/AT-20261117.pmtiles",
                byteCount = payload.size.toLong(),
                sha256 = OfflineCountryDigest.sha256Hex(payload),
                minimumZoom = 0,
                maximumZoom = 14
            )
        )
    )

    private fun initialDownload(country: OfflineCountry): OfflineCountryDownload = OfflineCountryDownload(
        country = country,
        roles = listOf(OfflineFileRole.BASEMAP),
        phase = OfflineDownloadPhase.DOWNLOADING,
        attemptId = 1L,
        writtenBytes = 0L,
        totalBytes = country.files.sumOf { it.byteCount }
    )

    private class MutablePolicy(initial: TileNetworkConditions) : TileNetworkPolicy {
        private val state = MutableStateFlow(initial)
        override val conditions: StateFlow<TileNetworkConditions> = state
        override val allowsInteractiveRequests: StateFlow<Boolean> = MutableStateFlow(true)
        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, state.value, simulatesOffline = false)

        fun update(newConditions: TileNetworkConditions) {
            state.value = newConditions
        }
    }

    private class RecordingCallbacks(var download: OfflineCountryDownload) : OfflineCountryDownloadExecutor.Callbacks {
        val failures = mutableListOf<OfflineDownloadFailure>()

        override fun currentDownload(countryId: String): OfflineCountryDownload? =
            download.takeIf { it.country.id == countryId }

        override fun updateDownload(
            countryId: String,
            attemptId: Long,
            transform: (OfflineCountryDownload) -> OfflineCountryDownload
        ) {
            if (download.country.id == countryId && download.attemptId == attemptId) {
                download = transform(download)
            }
        }

        override suspend fun failDownload(
            countryId: String,
            attemptId: Long,
            failure: OfflineDownloadFailure,
            writtenBytes: Long?,
            stagedRoles: Set<OfflineFileRole>?
        ): Boolean {
            failures += failure
            download = download.copy(writtenBytes = writtenBytes ?: download.writtenBytes)
            return true
        }

        override suspend fun commitPendingPhase(
            countryId: String,
            attemptId: Long,
            targetPhase: OfflineDownloadPhase,
            writtenBytes: Long?,
            stagedRoles: Set<OfflineFileRole>?,
            connectionRetry: OfflineConnectionRetry?
        ): OfflineCountryDownloadExecutor.PendingTransitionResult {
            download = download.copy(
                phase = targetPhase,
                writtenBytes = writtenBytes ?: download.writtenBytes,
                stagedRoles = stagedRoles ?: download.stagedRoles,
                connectionRetry = connectionRetry ?: download.connectionRetry
            )
            return OfflineCountryDownloadExecutor.PendingTransitionResult.Committed(download)
        }

        override suspend fun finishStaged(
            countryId: String,
            download: OfflineCountryDownload
        ): OfflineDownloadExecutionResult = OfflineDownloadExecutionResult.COMPLETED

        override suspend fun failVerification(
            countryId: String,
            download: OfflineCountryDownload,
            rejectedFiles: List<OfflineCountryFile>,
            failure: OfflineDownloadFailure
        ): OfflineDownloadExecutionResult = OfflineDownloadExecutionResult.FAILED

        override suspend fun installAndCommit(
            countryId: String,
            download: OfflineCountryDownload,
            files: List<OfflineCountryFile>,
            installedAtEpochMillis: Long
        ): OfflineDownloadExecutionResult = OfflineDownloadExecutionResult.COMPLETED
    }

    private companion object {
        const val CHUNK_BYTES = 32L
    }
}
