package app.openhikes.core.data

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
import app.openhikes.core.network.OfflineCountryServer
import app.openhikes.core.network.OfflineFileTransferStatus
import app.openhikes.core.network.TileNetworkPolicy
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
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

@OptIn(ExperimentalCoroutinesApi::class)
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

        override suspend fun failVerificationDamaged(
            countryId: String,
            download: OfflineCountryDownload,
            damagedFiles: List<OfflineCountryFile>
        ): OfflineDownloadExecutionResult = OfflineDownloadExecutionResult.FAILED

        override suspend fun installAndCommit(
            countryId: String,
            download: OfflineCountryDownload,
            files: List<OfflineCountryFile>,
            installedAtEpochMillis: Long
        ): OfflineDownloadExecutionResult = OfflineDownloadExecutionResult.COMPLETED
    }
}
