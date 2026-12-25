package app.openhikes.core.data

import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.offline.OfflineCountryDigest
import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.model.HikeListSort
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineCountryManifest
import app.openhikes.core.model.OfflineDownloadFailure
import app.openhikes.core.model.OfflineDownloadPhase
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.PendingCountryDownload
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.ThermalSeverity
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.network.OfflineCountryServer
import app.openhikes.core.network.OfflineFileTransferStatus
import app.openhikes.core.network.TileNetworkPolicy
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.pmtiles.PMTilesWriter
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Verifies reconciliation between persisted `pending.json` transfers and WorkManager unique-work
 * state / operation outcomes across process restarts, partial transfers, failed enqueues, and
 * concurrent cancellations or newer builds.
 */
class OfflineCountryWorkReconciliationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun reopeningWithoutWifiPreservesQueuedRequestWithoutReplacingChainAndReconnectFinishesOnce() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val tileBytes = "austria-queued-wifi".encodeToByteArray()
        val archive = buildArchive(tileBytes)
        val austria = buildCountry("AT", "20261117", archive)
        val server = FakeCountryServer(
            manifest = OfflineCountryManifest(1, listOf(austria)),
            payloads = mapOf(austria.files.single().fileName to archive)
        )
        val harness = createHarness(server, dispatcher)
        try {
            harness.repository.refreshCatalog()
            harness.networkPolicy.update(TileNetworkConditions(isOnline = true, isMetered = true))
            harness.repository.downloadCountry("AT")
            assertThat(harness.repository.state.value.downloads["AT"]?.phase)
                .isEqualTo(OfflineDownloadPhase.WAITING_FOR_WIFI)
            assertThat(harness.scheduler.isHeldBack("AT", harness.networkPolicy.conditions.value)).isTrue()
            assertThat(harness.scheduler.enqueuedIds).containsExactly("AT")

            // Process is reclaimed and Offline Maps reopens before unmetered Wi-Fi returns.
            val reopened = harness.newRepository()
            reopened.start()
            val restored = reopened.state.value.downloads["AT"]
            assertThat(restored?.phase).isEqualTo(OfflineDownloadPhase.WAITING_FOR_WIFI)
            assertThat(restored?.failure).isNull()
            assertThat(harness.scheduler.enqueuedIds).hasSize(1)

            // Reconnecting unmetered Wi-Fi lets the existing queued work finish exactly once.
            harness.networkPolicy.update(TileNetworkConditions(isOnline = true, isMetered = false))
            assertThat(reopened.runScheduledDownloadStep("AT").result)
                .isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
            assertThat(server.transferCount).isEqualTo(1)
            assertThat(reopened.state.value.installed.keys).containsExactly("AT")
            assertThat(reopened.state.value.downloads).isEmpty()
            assertThat(harness.archives.readBasemapTile(TileAddress(14, 8_770, 5_710))).isEqualTo(tileBytes)
        } finally {
            harness.archives.close()
        }
    }

    /**
     * Ten percent left, no charger and Battery Saver off: the row says that the country is downloading, so
     * WorkManager must have nothing to wait for, at the tap, after a relaunch, between slices and in an update.
     */
    @Test
    fun aLowBatteryHoldsBackNoQueuedWorkWhoseRowSaysItIsDownloading() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val archive = buildArchive("austria-low-battery".encodeToByteArray())
        val update = buildArchive("austria-low-battery-update".encodeToByteArray())
        val server = FakeCountryServer(
            manifest = OfflineCountryManifest(1, listOf(buildCountry("AT", "20261117", archive))),
            payloads = mapOf("AT-20261117.pmtiles" to archive, "AT-20261201.pmtiles" to update)
        )
        val harness = createHarness(server, dispatcher)
        try {
            harness.scheduler.isBatteryLow = true
            harness.repository.refreshCatalog()
            harness.repository.downloadCountry("AT")
            harness.assertDownloadingWithNothingToWaitFor(harness.repository)

            // The app is closed and opened again before the work ran.
            val reopened = harness.newRepository()
            reopened.start()
            harness.assertDownloadingWithNothingToWaitFor(reopened)

            // The first slice ends, and the next one is queued as the worker queues it.
            harness.executor.maxAttemptBytes = 40L
            val slice = reopened.runScheduledDownloadStep("AT")
            assertThat(slice.result).isEqualTo(OfflineDownloadExecutionResult.CONTINUE_SLICE)
            reopened.continueScheduledDownload("AT", slice.attemptId) {
                harness.scheduler.enqueueContinuation("AT", slice.delayMillis, slice.tryAtEpochMillis)
            }
            harness.assertDownloadingWithNothingToWaitFor(reopened)
            harness.executor.maxAttemptBytes = OfflineCountryDownloadExecutor.DEFAULT_MAX_ATTEMPT_BYTES
            assertThat(reopened.runScheduledDownloadStep("AT").result)
                .isEqualTo(OfflineDownloadExecutionResult.COMPLETED)

            server.manifest = OfflineCountryManifest(1, listOf(buildCountry("AT", "20261201", update)))
            reopened.refreshCatalog()
            reopened.downloadCountry("AT")
            harness.assertDownloadingWithNothingToWaitFor(reopened)
            assertThat(reopened.runScheduledDownloadStep("AT").result)
                .isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
            assertThat(reopened.state.value.installed["AT"]?.country?.build).isEqualTo("20261201")
        } finally {
            harness.archives.close()
        }
    }

    private fun Harness.assertDownloadingWithNothingToWaitFor(repository: DefaultOfflineCountryRepository) {
        assertThat(repository.state.value.downloads["AT"]?.phase).isEqualTo(OfflineDownloadPhase.DOWNLOADING)
        assertThat(scheduler.isHeldBack("AT", networkPolicy.conditions.value)).isFalse()
    }

    @Test
    fun reopeningWithActivePartialPreservesProgressAcrossBlockedAndRunningWorkWithoutReplacingChain() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val tileBytes = "austria-active-partial".encodeToByteArray()
        val archive = buildArchive(tileBytes)
        val sliceBudget = 40L
        val austria = buildCountry("AT", "20261117", archive)
        val server = FakeCountryServer(
            manifest = OfflineCountryManifest(1, listOf(austria)),
            payloads = mapOf(austria.files.single().fileName to archive)
        )
        val harness = createHarness(server, dispatcher)
        try {
            harness.executor.maxAttemptBytes = sliceBudget
            harness.repository.refreshCatalog()
            harness.repository.downloadCountry("AT")
            assertThat(harness.repository.runScheduledDownloadStep("AT").result)
                .isEqualTo(OfflineDownloadExecutionResult.CONTINUE_SLICE)
            val partialFile = harness.store.partialFileFor(austria.files.single())
            assertThat(partialFile.length()).isEqualTo(sliceBudget)

            // App restarts while a continuation slice is BLOCKED behind the previous work item.
            harness.scheduler.workStates["AT"] = OfflineDownloadWorkState.BLOCKED
            val reopenedBlocked = harness.newRepository()
            reopenedBlocked.start()
            assertThat(reopenedBlocked.state.value.downloads["AT"]?.phase).isEqualTo(OfflineDownloadPhase.DOWNLOADING)
            assertThat(reopenedBlocked.state.value.downloads["AT"]?.failure).isNull()
            assertThat(reopenedBlocked.state.value.downloads["AT"]?.writtenBytes).isEqualTo(sliceBudget)
            assertThat(harness.scheduler.enqueuedIds).hasSize(1)

            // App restarts while the worker is actively RUNNING.
            harness.scheduler.workStates["AT"] = OfflineDownloadWorkState.RUNNING
            val reopenedRunning = harness.newRepository()
            reopenedRunning.start()
            assertThat(reopenedRunning.state.value.downloads["AT"]?.phase).isEqualTo(OfflineDownloadPhase.DOWNLOADING)
            assertThat(reopenedRunning.state.value.downloads["AT"]?.writtenBytes).isEqualTo(sliceBudget)
            assertThat(harness.scheduler.enqueuedIds).hasSize(1)

            // Remaining slice resumes from byte 40 and installs cleanly.
            harness.executor.maxAttemptBytes = OfflineCountryDownloadExecutor.DEFAULT_MAX_ATTEMPT_BYTES
            assertThat(reopenedRunning.runScheduledDownloadStep("AT").result)
                .isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
            assertThat(server.recordedStartOffsets.last()).isEqualTo(sliceBudget)
            assertThat(reopenedRunning.state.value.installed.keys).containsExactly("AT")
        } finally {
            harness.archives.close()
        }
    }

    @Test
    fun failedInitialEnqueueIsRecoverableWithoutLosingPartialFilesAndDoesNotAutoRestartOnRelaunch() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val tileBytes = "austria-failed-enqueue".encodeToByteArray()
        val archive = buildArchive(tileBytes)
        val austria = buildCountry("AT", "20261117", archive)
        val file = austria.files.single()
        val server = FakeCountryServer(
            manifest = OfflineCountryManifest(1, listOf(austria)),
            payloads = mapOf(file.fileName to archive)
        )
        val harness = createHarness(server, dispatcher)
        try {
            harness.repository.refreshCatalog()
            harness.networkPolicy.update(TileNetworkConditions(isOnline = true, isMetered = true))
            harness.scheduler.nextEnqueueResult = OfflineDownloadEnqueueResult.FAILED

            harness.repository.downloadCountry("AT")
            val failed = harness.repository.state.value.downloads["AT"]
            assertThat(failed?.phase).isEqualTo(OfflineDownloadPhase.FAILED)
            assertThat(failed?.failure).isEqualTo(OfflineDownloadFailure.CONNECTION)

            // Reopening after a failed enqueue keeps it failed without auto-enqueuing or transferring.
            val reopened = harness.newRepository()
            reopened.start()
            assertThat(reopened.state.value.downloads["AT"]?.phase).isEqualTo(OfflineDownloadPhase.FAILED)
            assertThat(reopened.state.value.downloads["AT"]?.failure).isEqualTo(OfflineDownloadFailure.CONNECTION)
            assertThat(harness.scheduler.enqueuedIds).hasSize(1)
            assertThat(reopened.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.FAILED)
            assertThat(server.transferCount).isEqualTo(0)

            // Seed a partial file and fail retry's enqueue: partial bytes stay intact for the next retry.
            val partialFile = harness.store.partialFileFor(file)
            partialFile.parentFile?.mkdirs()
            partialFile.writeBytes(archive.copyOfRange(0, 32))
            reopened.retryDownload("AT")
            assertThat(reopened.state.value.downloads["AT"]?.phase).isEqualTo(OfflineDownloadPhase.FAILED)
            assertThat(reopened.state.value.downloads["AT"]?.writtenBytes).isEqualTo(32L)
            assertThat(partialFile.length()).isEqualTo(32L)

            // Once WorkManager accepts the retry enqueue and Wi-Fi returns, it resumes from byte 32 and installs.
            harness.scheduler.nextEnqueueResult = OfflineDownloadEnqueueResult.ENQUEUED
            harness.networkPolicy.update(TileNetworkConditions(isOnline = true, isMetered = false))
            reopened.retryDownload("AT")
            assertThat(reopened.state.value.downloads["AT"]?.phase).isEqualTo(OfflineDownloadPhase.DOWNLOADING)
            assertThat(reopened.runScheduledDownloadStep("AT").result)
                .isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
            assertThat(server.recordedStartOffsets.single()).isEqualTo(32L)
            assertThat(reopened.state.value.installed.keys).containsExactly("AT")
        } finally {
            harness.archives.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun delayedInitialEnqueueGuardsStaleResultsAgainstCancellationAndNewerBuild() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val v1Archive = buildArchive("v1-bytes".encodeToByteArray())
        val v2Archive = buildArchive("v2-bytes".encodeToByteArray())
        val v1Country = buildCountry("AT", "20261117", v1Archive)
        val v2Country = buildCountry("AT", "20261201", v2Archive)
        val server = FakeCountryServer(
            manifest = OfflineCountryManifest(1, listOf(v1Country)),
            payloads = mapOf("AT-20261117.pmtiles" to v1Archive, "AT-20261201.pmtiles" to v2Archive)
        )
        val harness = createHarness(server, dispatcher)
        try {
            harness.repository.refreshCatalog()

            // Case 1: Cancel while initial enqueue is delayed, then enqueue fails -> stays cancelled.
            val (entered1, release1) = gateInitialEnqueue(harness.scheduler)
            val startJob1 = async { harness.repository.downloadCountry("AT") }
            entered1.await()
            val cancelJob1 = async { harness.repository.cancelDownload("AT") }
            runCurrent()
            release1.complete(OfflineDownloadEnqueueResult.FAILED)
            startJob1.await()
            cancelJob1.await()
            assertThat(harness.repository.state.value.downloads).isEmpty()

            // Case 2: Cancel v1 and start v2 while v1's enqueue is delayed, then v1's enqueue fails -> v2 stays intact.
            val (entered2, release2) = gateInitialEnqueue(harness.scheduler)
            val v1Job = async { harness.repository.downloadCountry("AT") }
            entered2.await()
            server.manifest = OfflineCountryManifest(1, listOf(v2Country))
            harness.repository.refreshCatalog()
            val cancelJob2 = async { harness.repository.cancelDownload("AT") }
            runCurrent()
            harness.scheduler.onEnqueue = null
            val v2Job = async { harness.repository.downloadCountry("AT") }
            runCurrent()
            release2.complete(OfflineDownloadEnqueueResult.FAILED)
            v1Job.await()
            cancelJob2.await()
            v2Job.await()
            val live = harness.repository.state.value.downloads["AT"]
            assertThat(live?.country?.build).isEqualTo("20261201")
            assertThat(live?.phase).isEqualTo(OfflineDownloadPhase.DOWNLOADING)
            assertThat(harness.scheduler.workState("AT")).isEqualTo(OfflineDownloadWorkState.ENQUEUED)
        } finally {
            harness.archives.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cancellationRetiresTheAttemptBeforeAQueuedContinuationCanSubmit() = runTest {
        val archive = buildArchive("queued".encodeToByteArray())
        val country = buildCountry("AT", "20261117", archive)
        val server = FakeCountryServer(
            manifest = OfflineCountryManifest(1, listOf(country)),
            payloads = mapOf(country.files.single().fileName to archive)
        )
        val harness = createHarness(server, StandardTestDispatcher(testScheduler))
        val (entered, release) = gateInitialEnqueue(harness.scheduler)
        try {
            harness.repository.refreshCatalog()
            val startJob = async { harness.repository.downloadCountry("AT") }
            entered.await()
            // The worker already knows its attempt before cancellation removes it from state.
            val attemptId = harness.repository.state.value.downloads.getValue("AT").attemptId
            val cancelJob = async { harness.repository.cancelDownload("AT") }
            runCurrent()
            // Resume a queued continuation immediately when cancel releases the submission lock.
            val continuation = async(UnconfinedTestDispatcher(testScheduler)) {
                harness.repository.continueScheduledDownload("AT", attemptId) {
                    harness.scheduler.enqueueContinuation("AT")
                }
            }
            release.complete(OfflineDownloadEnqueueResult.ENQUEUED)
            startJob.await()
            cancelJob.await()
            assertThat(continuation.await()).isNull()
            assertThat(harness.repository.state.value.downloads).isEmpty()
            assertThat(harness.scheduler.cancelledIds).containsExactly("AT")
            assertThat(harness.scheduler.operations).containsExactly("enqueue AT", "cancel AT").inOrder()
            assertThat(harness.scheduler.workState("AT")).isEqualTo(OfflineDownloadWorkState.CANCELLED)
        } finally {
            // The initial scheduler submission is non-cancellable, even on a failed assertion.
            release.complete(OfflineDownloadEnqueueResult.FAILED)
            harness.archives.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun lateSuccessfulEnqueueOfCancelledBuildNeitherReplacesNorCancelsNewerBuild() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val v1Archive = buildArchive("v1-bytes".encodeToByteArray())
        val v2Tile = "v2-bytes".encodeToByteArray()
        val v2Archive = buildArchive(v2Tile)
        val v1Country = buildCountry("AT", "20261117", v1Archive)
        val v2Country = buildCountry("AT", "20261201", v2Archive)
        val server = FakeCountryServer(
            manifest = OfflineCountryManifest(1, listOf(v1Country)),
            payloads = mapOf("AT-20261117.pmtiles" to v1Archive, "AT-20261201.pmtiles" to v2Archive)
        )
        val harness = createHarness(server, dispatcher)
        try {
            harness.repository.refreshCatalog()
            val (entered, release) = gateInitialEnqueue(harness.scheduler)
            val v1Job = async { harness.repository.downloadCountry("AT") }
            entered.await()
            server.manifest = OfflineCountryManifest(1, listOf(v2Country))
            harness.repository.refreshCatalog()
            val cancelJob = async { harness.repository.cancelDownload("AT") }
            runCurrent()
            harness.scheduler.onEnqueue = null
            val v2Job = async { harness.repository.downloadCountry("AT") }
            runCurrent()

            // v1's request lands late but successfully: the cancel and v2's request follow it, in order.
            release.complete(OfflineDownloadEnqueueResult.ENQUEUED)
            v1Job.await()
            cancelJob.await()
            v2Job.await()
            assertThat(harness.scheduler.operations)
                .containsExactly("enqueue AT", "cancel AT", "enqueue AT")
                .inOrder()
            assertThat(harness.scheduler.workState("AT")).isEqualTo(OfflineDownloadWorkState.ENQUEUED)
            val live = harness.repository.state.value.downloads["AT"]
            assertThat(live?.country?.build).isEqualTo("20261201")
            assertThat(live?.phase).isEqualTo(OfflineDownloadPhase.DOWNLOADING)

            assertThat(
                harness.repository.runScheduledDownloadStep("AT").result
            ).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
            assertThat(server.transferCount).isEqualTo(1)
            assertThat(harness.repository.state.value.installed["AT"]?.country?.build).isEqualTo("20261201")
            assertThat(harness.archives.readBasemapTile(TileAddress(14, 8_770, 5_710))).isEqualTo(v2Tile)
        } finally {
            harness.archives.close()
        }
    }

    @Test
    fun failedWorkLookupKeepsQueuedDownloadUntilWorkManagerAnswers() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val tileBytes = "austria-lookup-failure".encodeToByteArray()
        val archive = buildArchive(tileBytes)
        val austria = buildCountry("AT", "20261117", archive)
        val germanyArchive = buildArchive("germany-lookup-failure".encodeToByteArray())
        val germany = buildCountry("DE", "20261117", germanyArchive)
        val server = FakeCountryServer(
            manifest = OfflineCountryManifest(1, listOf(austria, germany)),
            payloads = mapOf(
                austria.files.single().fileName to archive,
                germany.files.single().fileName to germanyArchive
            )
        )
        val harness = createHarness(server, dispatcher)
        try {
            harness.repository.refreshCatalog()
            harness.networkPolicy.update(TileNetworkConditions(isOnline = true, isMetered = true))
            harness.repository.downloadCountry("AT")
            harness.repository.downloadCountry("DE")
            // DE's request is gone from WorkManager; AT's is still queued for Wi-Fi.
            harness.scheduler.workStates.remove("DE")

            // Every lookup fails while the reclaimed process relaunches: neither is called failed.
            harness.scheduler.failingLookups = Int.MAX_VALUE
            val reopened = harness.newRepository()
            reopened.start()
            for (countryId in listOf("AT", "DE")) {
                assertThat(reopened.state.value.downloads[countryId]?.phase)
                    .isEqualTo(OfflineDownloadPhase.WAITING_FOR_WIFI)
                assertThat(reopened.state.value.downloads[countryId]?.failure).isNull()
            }

            // Once WorkManager answers, the missing request fails for a retry; the queued one keeps waiting.
            harness.scheduler.failingLookups = 0
            reopened.refreshCatalog()
            assertThat(reopened.state.value.downloads["AT"]?.phase).isEqualTo(OfflineDownloadPhase.WAITING_FOR_WIFI)
            assertThat(reopened.state.value.downloads["DE"]?.phase).isEqualTo(OfflineDownloadPhase.FAILED)
            assertThat(reopened.state.value.downloads["DE"]?.failure).isEqualTo(OfflineDownloadFailure.CONNECTION)

            // The original request runs when Wi-Fi returns and installs exactly once, without a new request.
            harness.networkPolicy.update(TileNetworkConditions(isOnline = true, isMetered = false))
            assertThat(reopened.runScheduledDownloadStep("AT").result)
                .isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
            assertThat(server.transferCount).isEqualTo(1)
            assertThat(harness.scheduler.enqueuedIds).containsExactly("AT", "DE")
            assertThat(reopened.state.value.installed.keys).containsExactly("AT")
            assertThat(harness.archives.readBasemapTile(TileAddress(14, 8_770, 5_710))).isEqualTo(tileBytes)
        } finally {
            harness.archives.close()
        }
    }

    /**
     * A phone with no storage left: WorkManager cannot be asked at the launch, and by the time there is
     * room it has emptied its queue. Nothing starts by itself then, in the space the hiker just freed.
     */
    @Test
    fun aRequestLostOnAFullPhoneFailsWithoutStartingAgainAndARetryGoesOnFromItsPartialFile() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val archive = buildArchive("austria-lost-request".encodeToByteArray())
        val austria = buildCountry("AT", "20261117", archive)
        val server = FakeCountryServer(
            manifest = OfflineCountryManifest(1, listOf(austria)),
            payloads = mapOf(austria.files.single().fileName to archive)
        )
        val harness = createHarness(server, dispatcher)
        val sliceBudget = 40L
        try {
            harness.executor.maxAttemptBytes = sliceBudget
            harness.repository.refreshCatalog()
            harness.repository.downloadCountry("AT")
            assertThat(harness.repository.runScheduledDownloadStep("AT").result)
                .isEqualTo(OfflineDownloadExecutionResult.CONTINUE_SLICE)
            val askedFor = harness.scheduler.enqueuedIds.toList()
            harness.scheduler.failingLookups = Int.MAX_VALUE
            val reopened = harness.newRepository()
            reopened.start()
            assertThat(reopened.state.value.downloads["AT"]?.failure).isNull()

            harness.scheduler.failingLookups = 0
            harness.scheduler.workStates.clear()
            reopened.refreshCatalog()
            assertThat(reopened.state.value.downloads["AT"]?.phase).isEqualTo(OfflineDownloadPhase.FAILED)
            assertThat(harness.scheduler.enqueuedIds).isEqualTo(askedFor)

            reopened.retryDownload("AT")
            assertThat(harness.scheduler.enqueuedIds).hasSize(askedFor.size + 1)
            assertThat(reopened.runScheduledDownloadStep("AT").result)
                .isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
            assertThat(server.recordedStartOffsets.last()).isEqualTo(sliceBudget)
            assertThat(reopened.state.value.installed.keys).containsExactly("AT")
        } finally {
            harness.archives.close()
        }
    }

    /** WorkManager's own database does not open on such a phone, and no failure could be written down. */
    @Test
    fun aDownloadTooBigForThePhoneSaysSoAtLaunchUnlessItsWorkIsConfirmedAlive() = runTest {
        val archive = buildArchive("austria-full-phone".encodeToByteArray())
        val austria = buildCountry("AT", "20261117", archive)
        val server = FakeCountryServer(OfflineCountryManifest(1, listOf(austria)), payloads = emptyMap())
        val harness = createHarness(server, StandardTestDispatcher(testScheduler))
        val space = OfflineDownloadPhase.FAILED to OfflineDownloadFailure.SPACE
        val connection = OfflineDownloadPhase.FAILED to OfflineDownloadFailure.CONNECTION
        val downloading = OfflineDownloadPhase.DOWNLOADING to null
        // By the state of the work: on a phone with no room, and on one with just enough to go on.
        val rows = mapOf(
            OfflineDownloadWorkState.UNKNOWN to (space to downloading),
            OfflineDownloadWorkState.MISSING to (space to connection),
            OfflineDownloadWorkState.ENQUEUED to (downloading to downloading)
        )
        try {
            harness.store.writePending(listOf(PendingCountryDownload(austria, listOf(OfflineFileRole.BASEMAP))))
            for ((workState, expected) in rows) {
                harness.scheduler.workStates["AT"] = workState
                val leastFree = archive.size + OfflineCountryStore.SPARE_BYTES_UNDER_WAY
                val shown = listOf(leastFree - 1L, leastFree).map { free ->
                    harness.freeBytes = free
                    val launched = harness.newRepository().also { it.start() }
                    launched.state.value.downloads["AT"]?.let { it.phase to it.failure }
                }
                assertWithMessage("$workState").that(shown).containsExactly(expected.first, expected.second).inOrder()
            }
        } finally {
            harness.archives.close()
        }
    }

    @Test
    fun failedWorkLookupAtLaunchLetsTheOriginalRequestRunAndInstallOnce() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val tileBytes = "austria-first-lookup-throws".encodeToByteArray()
        val archive = buildArchive(tileBytes)
        val austria = buildCountry("AT", "20261117", archive)
        val server = FakeCountryServer(
            manifest = OfflineCountryManifest(1, listOf(austria)),
            payloads = mapOf(austria.files.single().fileName to archive)
        )
        val harness = createHarness(server, dispatcher)
        try {
            harness.repository.refreshCatalog()
            harness.repository.downloadCountry("AT")

            // Only the launch lookup throws; the original request then wakes before anything asks again.
            harness.scheduler.failingLookups = 1
            val reopened = harness.newRepository()
            reopened.ensurePrepared()
            assertThat(reopened.state.value.downloads["AT"]?.phase).isEqualTo(OfflineDownloadPhase.DOWNLOADING)
            assertThat(reopened.runScheduledDownloadStep("AT").result)
                .isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
            reopened.start()
            assertThat(server.transferCount).isEqualTo(1)
            assertThat(harness.scheduler.enqueuedIds).containsExactly("AT")
            assertThat(reopened.state.value.installed.keys).containsExactly("AT")
            assertThat(reopened.state.value.downloads).isEmpty()
        } finally {
            harness.archives.close()
        }
    }

    @Test
    fun terminalTransferFailureSurvivesProcessDeathWithoutTransferringAgainUntilRetry() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val tileBytes = "austria-terminal-failure".encodeToByteArray()
        val archive = buildArchive(tileBytes)
        val sliceBudget = 40L
        val austria = buildCountry("AT", "20261117", archive)
        val file = austria.files.single()
        val server = FakeCountryServer(
            manifest = OfflineCountryManifest(1, listOf(austria)),
            payloads = mapOf(file.fileName to archive)
        )
        val harness = createHarness(server, dispatcher)
        try {
            harness.executor.maxAttemptBytes = sliceBudget
            harness.repository.refreshCatalog()
            harness.repository.downloadCountry("AT")
            assertThat(harness.repository.runScheduledDownloadStep("AT").result)
                .isEqualTo(OfflineDownloadExecutionResult.CONTINUE_SLICE)

            // The next slice hits an unusable range response, a terminal failure.
            server.failNextTransfer = true
            assertThat(harness.repository.runScheduledDownloadStep("AT").result)
                .isEqualTo(OfflineDownloadExecutionResult.FAILED)
            assertThat(harness.repository.state.value.downloads["AT"]?.failure)
                .isEqualTo(OfflineDownloadFailure.CONNECTION)
            val transfersAtFailure = server.transferCount

            // The process is reclaimed before WorkManager records the result, so it re-runs the request.
            harness.scheduler.workStates["AT"] = OfflineDownloadWorkState.ENQUEUED
            val reopened = harness.newRepository()
            reopened.start()
            val restored = reopened.state.value.downloads["AT"]
            assertThat(restored?.phase).isEqualTo(OfflineDownloadPhase.FAILED)
            assertThat(restored?.failure).isEqualTo(OfflineDownloadFailure.CONNECTION)
            assertThat(restored?.writtenBytes).isEqualTo(sliceBudget)
            assertThat(reopened.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.FAILED)
            assertThat(server.transferCount).isEqualTo(transfersAtFailure)
            val partialFile = harness.store.partialFileFor(file)
            assertThat(partialFile.length()).isEqualTo(sliceBudget)

            // Only the hiker's retry transfers again, from the kept partial bytes.
            harness.executor.maxAttemptBytes = OfflineCountryDownloadExecutor.DEFAULT_MAX_ATTEMPT_BYTES
            reopened.retryDownload("AT")
            assertThat(reopened.runScheduledDownloadStep("AT").result)
                .isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
            assertThat(server.recordedStartOffsets.last()).isEqualTo(sliceBudget)
            assertThat(reopened.state.value.installed.keys).containsExactly("AT")
        } finally {
            harness.archives.close()
        }
    }

    private fun gateInitialEnqueue(
        scheduler: FakeScheduler
    ): Pair<CompletableDeferred<Unit>, CompletableDeferred<OfflineDownloadEnqueueResult>> {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<OfflineDownloadEnqueueResult>()
        scheduler.onEnqueue = {
            entered.complete(Unit)
            release.await()
        }
        return entered to release
    }

    @Test
    fun cancelledOrFailedWorkIsNotRestartedWhileStagedVerificationAndPowerPausesStayIntact() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val atArchive = buildArchive("at-staged".encodeToByteArray())
        val chArchive = buildArchive("ch-paused".encodeToByteArray())
        val deArchive = buildArchive("de-cancelled".encodeToByteArray())
        val austria = buildCountry("AT", "20261117", atArchive)
        val switzerland = buildCountry("CH", "20261117", chArchive)
        val germany = buildCountry("DE", "20261117", deArchive)
        val server = FakeCountryServer(
            manifest = OfflineCountryManifest(1, listOf(austria, switzerland, germany)),
            payloads = mapOf(
                austria.files.single().fileName to atArchive,
                switzerland.files.single().fileName to chArchive,
                germany.files.single().fileName to deArchive
            )
        )
        val harness = createHarness(server, dispatcher)
        try {
            harness.store.prepare()
            // AT is fully staged with MISSING WorkManager work -> still eligible for verification & install.
            harness.store.stagedFileFor(austria.files.single()).writeBytes(atArchive)
            // CH is paused for power with ENQUEUED WorkManager retry -> stays PAUSED_CONSERVING.
            harness.scheduler.workStates["CH"] = OfflineDownloadWorkState.ENQUEUED
            // DE was deliberately cancelled in WorkManager -> recovers as FAILED, never auto-restarted.
            harness.scheduler.workStates["DE"] = OfflineDownloadWorkState.CANCELLED
            harness.store.writePending(
                listOf(
                    PendingCountryDownload(austria, listOf(OfflineFileRole.BASEMAP)),
                    PendingCountryDownload(switzerland, listOf(OfflineFileRole.BASEMAP), pausedConserving = true),
                    PendingCountryDownload(germany, listOf(OfflineFileRole.BASEMAP))
                )
            )

            val repo = harness.newRepository()
            repo.start()

            assertThat(repo.state.value.installed.keys).containsExactly("AT")
            assertThat(repo.state.value.downloads["CH"]?.phase).isEqualTo(OfflineDownloadPhase.PAUSED_CONSERVING)
            assertThat(repo.state.value.downloads["DE"]?.phase).isEqualTo(OfflineDownloadPhase.FAILED)
            assertThat(repo.state.value.downloads["DE"]?.failure).isEqualTo(OfflineDownloadFailure.CONNECTION)
            assertThat(harness.scheduler.enqueuedIds).isEmpty()
            assertThat(repo.runScheduledDownloadStep("DE").result).isEqualTo(OfflineDownloadExecutionResult.FAILED)
            assertThat(server.transferCount).isEqualTo(0)
        } finally {
            harness.archives.close()
        }
    }

    private fun buildArchive(payload: ByteArray): ByteArray = PMTilesWriter.buildArchive(
        tiles = listOf(PMTilesWriter.TileSpec(z = 14, x = 8_770, y = 5_710, payload = payload))
    )

    private fun buildCountry(id: String, build: String, basemapBytes: ByteArray): OfflineCountry = OfflineCountry(
        id = id,
        build = build,
        schema = 4,
        bounds = OfflineBounds(west = 9.5, south = 46.4, east = 17.2, north = 49.0),
        files = listOf(
            OfflineCountryFile(
                role = OfflineFileRole.BASEMAP,
                path = "countries/$id-$build.pmtiles",
                byteCount = basemapBytes.size.toLong(),
                sha256 = OfflineCountryDigest.sha256Hex(basemapBytes),
                minimumZoom = 0,
                maximumZoom = 14
            )
        )
    )

    private fun createHarness(server: FakeCountryServer, dispatcher: CoroutineDispatcher): Harness = Harness(
        directory = File(tempFolder.root, "OfflineCountries"),
        server = server,
        scheduler = FakeScheduler(),
        networkPolicy = MutableNetworkPolicy(),
        settingsRepo = InMemorySettingsRepo(),
        archives = OfflineCountryArchives(),
        clock = TestClock(initialEpochMillis = 50_000L),
        dispatcher = dispatcher
    )

    private class Harness(
        directory: File,
        val server: FakeCountryServer,
        val scheduler: FakeScheduler,
        val networkPolicy: MutableNetworkPolicy,
        val settingsRepo: InMemorySettingsRepo,
        val archives: OfflineCountryArchives,
        val clock: TestClock,
        val dispatcher: CoroutineDispatcher
    ) {
        var freeBytes = Long.MAX_VALUE
        val store = OfflineCountryStore(directory, usableBytes = { freeBytes })
        lateinit var executor: OfflineCountryDownloadExecutor
        val repository: DefaultOfflineCountryRepository = newRepository()

        fun newRepository(): DefaultOfflineCountryRepository {
            val exec = OfflineCountryDownloadExecutor(store, server, networkPolicy, clock, dispatcher)
            executor = exec
            val reconciler = OfflineCountryReconciler(
                store = store,
                archives = archives,
                launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
                ioDispatcher = dispatcher
            )
            return DefaultOfflineCountryRepository(
                store = store,
                server = server,
                scheduler = scheduler,
                tileNetworkPolicy = networkPolicy,
                userSettingsRepository = settingsRepo,
                executor = exec,
                reconciler = reconciler,
                applicationScope = CoroutineScope(dispatcher),
                ioDispatcher = dispatcher
            )
        }
    }

    private class FakeCountryServer(
        var manifest: OfflineCountryManifest,
        private val payloads: Map<String, ByteArray>
    ) : OfflineCountryServer {
        val recordedStartOffsets = mutableListOf<Long>()
        var failNextTransfer = false
        var transferCount = 0
            private set

        override suspend fun fetchManifest(): OfflineCountryManifest = manifest

        override fun fileUrl(file: OfflineCountryFile): String =
            "https://tiles.openhikes.app/countries/${file.fileName}"

        override suspend fun downloadFile(
            file: OfflineCountryFile,
            partialFile: File,
            destinationFile: File,
            maxBytesToTransfer: Long?,
            shouldContinue: () -> Boolean,
            onProgress: (Long) -> Unit
        ): OfflineFileTransferStatus {
            transferCount++
            val bytes = payloads.getValue(file.fileName)
            partialFile.parentFile?.mkdirs()
            val existing = if (partialFile.isFile) partialFile.length().toInt().coerceAtMost(bytes.size) else 0
            recordedStartOffsets.add(existing.toLong())
            if (failNextTransfer) {
                failNextTransfer = false
                throw IOException("Rejected unusable range response for ${file.fileName}")
            }
            val budget = maxBytesToTransfer?.toInt()?.coerceAtLeast(1) ?: (bytes.size - existing)
            val targetEnd = (existing + budget).coerceAtMost(bytes.size)
            if (!shouldContinue()) return OfflineFileTransferStatus.INTERRUPTED
            partialFile.appendBytes(bytes.copyOfRange(existing, targetEnd))
            onProgress(targetEnd.toLong())
            return if (targetEnd < bytes.size) {
                OfflineFileTransferStatus.PARTIAL_SLICE
            } else {
                destinationFile.parentFile?.mkdirs()
                destinationFile.delete()
                partialFile.renameTo(destinationFile)
                OfflineFileTransferStatus.COMPLETE
            }
        }
    }

    private class FakeScheduler : OfflineCountryDownloadScheduler {
        val enqueuedIds = mutableListOf<String>()
        val cancelledIds = mutableListOf<String>()
        val operations = mutableListOf<String>()
        val workStates = mutableMapOf<String, OfflineDownloadWorkState>()
        private val requests = mutableMapOf<String, OneTimeWorkRequest>()
        var isBatteryLow = false
        var nextEnqueueResult: OfflineDownloadEnqueueResult = OfflineDownloadEnqueueResult.ENQUEUED
        var onEnqueue: (suspend (String) -> OfflineDownloadEnqueueResult)? = null
        var failingLookups = 0

        override suspend fun enqueue(countryId: String): OfflineDownloadEnqueueResult {
            enqueuedIds.add(countryId)
            operations.add("enqueue $countryId")
            val result = onEnqueue?.invoke(countryId) ?: nextEnqueueResult
            if (result == OfflineDownloadEnqueueResult.ENQUEUED) {
                workStates[countryId] = OfflineDownloadWorkState.ENQUEUED
                requests[countryId] = WorkManagerOfflineCountryDownloadScheduler.buildWorkRequest(countryId)
            }
            return result
        }

        override suspend fun enqueueContinuation(
            countryId: String,
            delayMillis: Long,
            tryAtEpochMillis: Long?
        ): OfflineDownloadEnqueueResult {
            operations.add("continue $countryId")
            workStates[countryId] = OfflineDownloadWorkState.ENQUEUED
            requests[countryId] =
                WorkManagerOfflineCountryDownloadScheduler.buildWorkRequest(countryId, delayMillis, tryAtEpochMillis)
            return OfflineDownloadEnqueueResult.ENQUEUED
        }

        /** Whether WorkManager waits with [countryId]'s work, by the constraints of the app's own request. */
        fun isHeldBack(countryId: String, network: TileNetworkConditions): Boolean {
            val constraints = requests.getValue(countryId).workSpec.constraints
            val waitsForNetwork = constraints.requiredNetworkType == NetworkType.UNMETERED &&
                (!network.isOnline || network.isMetered)
            return waitsForNetwork || (constraints.requiresBatteryNotLow() && isBatteryLow)
        }

        override suspend fun workState(countryId: String): OfflineDownloadWorkState {
            if (failingLookups > 0) {
                failingLookups--
                error("WorkManager database unavailable")
            }
            return workStates[countryId] ?: OfflineDownloadWorkState.MISSING
        }

        override suspend fun cancel(countryId: String) {
            cancelledIds.add(countryId)
            operations.add("cancel $countryId")
            workStates[countryId] = OfflineDownloadWorkState.CANCELLED
        }
    }

    private class MutableNetworkPolicy : TileNetworkPolicy {
        private val conditionsFlow = MutableStateFlow(
            TileNetworkConditions(
                isOnline = true,
                isMetered = false,
                isDataSaverEnabled = false,
                isPowerSaveMode = false,
                thermalSeverity = ThermalSeverity.NOMINAL
            )
        )
        override val conditions: StateFlow<TileNetworkConditions> = conditionsFlow.asStateFlow()
        override val allowsInteractiveRequests: StateFlow<Boolean> = MutableStateFlow(true)
        fun update(next: TileNetworkConditions) {
            conditionsFlow.value = next
        }

        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, conditionsFlow.value)
    }

    private class InMemorySettingsRepo : UserSettingsRepository {
        private val state = MutableStateFlow(UserSettings())
        override val userSettings: Flow<UserSettings> = state.asStateFlow()
        override suspend fun setShowsHikingRoutes(enabled: Boolean) =
            state.update { it.copy(showsHikingRoutes = enabled) }

        override suspend fun setAutoPauseEnabled(enabled: Boolean) =
            state.update { it.copy(autoPauseEnabled = enabled) }

        override suspend fun setHikeRemindersEnabled(enabled: Boolean) =
            state.update { it.copy(hikeRemindersEnabled = enabled) }

        override suspend fun setLiveUpdatesEnabled(enabled: Boolean) =
            state.update { it.copy(liveUpdatesEnabled = enabled) }

        override suspend fun setKeepScreenAwake(enabled: Boolean) = state.update { it.copy(keepScreenAwake = enabled) }
        override suspend fun setAutoSaveTilesEnabled(enabled: Boolean) =
            state.update { it.copy(autoSaveTilesEnabled = enabled) }

        override suspend fun setSavePhotosToLibrary(enabled: Boolean) =
            state.update { it.copy(savePhotosToLibrary = enabled) }

        override suspend fun setSavesHikesToHealthConnect(enabled: Boolean) =
            state.update { it.copy(savesHikesToHealthConnect = enabled) }

        override suspend fun setBackgroundTrailTrackingEnabled(enabled: Boolean) =
            state.update { it.copy(backgroundTrailTrackingEnabled = enabled) }

        override suspend fun setCommonsPhotosEnabled(enabled: Boolean) =
            state.update { it.copy(commonsPhotosEnabled = enabled) }

        override suspend fun setMapStyleId(styleId: String) = state.update { it.copy(mapStyleId = styleId) }
        override suspend fun useOpenHikesMap() = Unit
        override suspend fun setRouteColoring(coloring: RouteColoring) =
            state.update { it.copy(routeColoring = coloring) }

        override suspend fun setOfflineCountriesExtraDetail(enabled: Boolean) =
            state.update { it.copy(offlineCountriesExtraDetail = enabled) }

        override suspend fun setOfflineCountriesElevationData(enabled: Boolean) =
            state.update { it.copy(offlineCountriesElevationData = enabled) }

        override suspend fun setJunctionWarningsEnabled(enabled: Boolean) =
            state.update { it.copy(junctionWarningsEnabled = enabled) }

        override suspend fun setShowsPlacePins(enabled: Boolean) = state.update { it.copy(showsPlacePins = enabled) }
        override suspend fun setTrailPhotosShown(shown: Boolean) = state.update { it.copy(trailPhotosShown = shown) }
        override suspend fun setMotionAccessAsked(asked: Boolean) = state.update { it.copy(motionAccessAsked = asked) }
        override suspend fun setMotionDisclosureAccepted(version: Int) =
            state.update { it.copy(motionDisclosureAcceptedVersion = version) }

        override suspend fun setNotificationsDeclined(declined: Boolean) =
            state.update { it.copy(notificationsDeclined = declined) }

        override suspend fun setPlaceSymbolVisible(symbol: TrailPlaceSymbol, visible: Boolean) =
            state.update { current ->
                val next = if (visible) current.hiddenPlaceSymbols - symbol else current.hiddenPlaceSymbols + symbol
                current.copy(hiddenPlaceSymbols = next)
            }

        override suspend fun setHikeListSort(sort: HikeListSort) = state.update { it.copy(hikeListSort = sort) }
        override suspend fun setWalkShareLayout(layout: WalkShareLayout) =
            state.update { it.copy(walkShareLayout = layout) }
    }
}
