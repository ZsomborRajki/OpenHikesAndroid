package app.openhikes.core.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.BackoffPolicy
import androidx.work.Configuration
import androidx.work.Constraints
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.offline.OfflineCountryDigest
import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.model.HikeListSort
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineCountriesState
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineCountryManifest
import app.openhikes.core.model.OfflineDownloadFailure
import app.openhikes.core.model.OfflineDownloadPhase
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.OfflineRemoval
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
import app.openhikes.core.network.OfflineConnectionException
import app.openhikes.core.network.OfflineCountryServer
import app.openhikes.core.network.OfflineFileTransferStatus
import app.openhikes.core.network.TileNetworkPolicy
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.pmtiles.PMTilesWriter
import com.google.common.truth.Truth.assertThat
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
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OfflineCountryDownloadWorkerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun workRequestWaitsForAnUnmeteredNetworkAndNothingElse() {
        val request = WorkManagerOfflineCountryDownloadScheduler.buildWorkRequest("AT")
        assertThat(request.workSpec.constraints)
            .isEqualTo(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
        assertThat(request.workSpec.input.getString(OfflineCountryDownloadWorker.KEY_COUNTRY_ID)).isEqualTo("AT")
        assertThat(request.workSpec.initialDelay).isEqualTo(0L)

        // The next try waits, and then for unmetered Wi-Fi like any other run.
        val nextTry = WorkManagerOfflineCountryDownloadScheduler.buildWorkRequest("AT", delayMillis = 60_000L)
        assertThat(nextTry.workSpec.initialDelay).isEqualTo(60_000L)
        assertThat(nextTry.workSpec.constraints).isEqualTo(request.workSpec.constraints)
    }

    @Test
    fun workRequestRetriesWithLinearBackoffSoAPausedDownloadResumesSoonAfterConservingEnds() {
        val request = WorkManagerOfflineCountryDownloadScheduler.buildWorkRequest("AT")
        assertThat(request.workSpec.backoffPolicy).isEqualTo(BackoffPolicy.LINEAR)
        assertThat(request.workSpec.backoffDelayDuration)
            .isEqualTo(WorkManagerOfflineCountryDownloadScheduler.RETRY_BACKOFF.toMillis())
    }

    @Test
    fun workerMapsRepositoryExecutionOutcomesAndSchedulesContinuationSlices() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val stubRepo = StubOfflineRepository(OfflineDownloadExecutionResult.RETRY_LATER)
        val stubScheduler = StubScheduler()

        val retryWorker = buildWorker(context, "AT", stubRepo, stubScheduler)
        assertThat(retryWorker.doWork()).isEqualTo(ListenableWorker.Result.retry())

        stubRepo.nextResult = OfflineDownloadExecutionResult.CONTINUE_SLICE
        val sliceWorker = buildWorker(context, "FR", stubRepo, stubScheduler)
        assertThat(sliceWorker.doWork()).isEqualTo(ListenableWorker.Result.success())
        assertThat(stubScheduler.continuedIds).containsExactly("FR")

        stubRepo.nextResult = OfflineDownloadExecutionResult.COMPLETED
        val completeWorker = buildWorker(context, "DE", stubRepo, stubScheduler)
        assertThat(completeWorker.doWork()).isEqualTo(ListenableWorker.Result.success())
        assertThat(stubRepo.executedIds).containsExactly("AT", "FR", "DE").inOrder()
    }

    @Test
    fun workerResumesMultiSliceDownloadIncludingFinalSubBufferSliceAndInstallsVerifiedArchive() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val tileBytes = "austria-multi-slice-tile".encodeToByteArray()
        val archive = PMTilesWriter.buildArchive(
            tiles = listOf(PMTilesWriter.TileSpec(z = 14, x = 8_770, y = 5_710, payload = tileBytes))
        )
        val sliceBudget = 40L
        assertThat(archive.size.toLong() % sliceBudget).isNotEqualTo(0L)
        val austria = buildCountry("AT", "20261117", archive)
        val server = ScriptedCountryServer(
            manifest = OfflineCountryManifest(1, listOf(austria)),
            payloads = mapOf("AT-20261117.pmtiles" to archive),
            ioDispatcher = dispatcher
        )
        val harness = createWorkerHarness(server, dispatcher, maxAttemptBytes = sliceBudget)
        try {
            harness.repository.refreshCatalog()
            harness.repository.downloadCountry("AT")

            val runs = driveWorkerUntilIdle(context, "AT", harness)

            val expectedSlices = ((archive.size.toLong() + sliceBudget - 1L) / sliceBudget).toInt()
            assertThat(runs).isEqualTo(expectedSlices)
            assertThat(server.recordedStartOffsets.first()).isEqualTo(0L)
            assertThat(server.recordedStartOffsets).isInStrictOrder()
            assertThat(harness.repository.state.value.installed["AT"]?.country?.build).isEqualTo("20261117")
            assertThat(harness.repository.state.value.downloads).isEmpty()
            assertThat(harness.archives.readBasemapTile(TileAddress(14, 8_770, 5_710))).isEqualTo(tileBytes)
        } finally {
            harness.archives.close()
        }
    }

    @Test
    fun workerFailsAtOnceOnAnAnswerItCannotUsePreservesPrefixAndRecoversOnRetry() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val tileBytes = "austria-resume-after-failure".encodeToByteArray()
        val archive = PMTilesWriter.buildArchive(
            tiles = listOf(PMTilesWriter.TileSpec(z = 14, x = 8_770, y = 5_710, payload = tileBytes))
        )
        val sliceBudget = 40L
        val austria = buildCountry("AT", "20261117", archive)
        val file = austria.files.single()
        val server = ScriptedCountryServer(
            manifest = OfflineCountryManifest(1, listOf(austria)),
            payloads = mapOf(file.fileName to archive),
            ioDispatcher = dispatcher
        )
        val harness = createWorkerHarness(server, dispatcher, maxAttemptBytes = sliceBudget)
        try {
            harness.repository.refreshCatalog()
            harness.repository.downloadCountry("AT")

            // Slice 1 advances the partial file and schedules a continuation.
            assertThat(buildWorker(context, "AT", harness.repository, harness.scheduler).doWork())
                .isEqualTo(ListenableWorker.Result.success())
            assertThat(harness.scheduler.continuedIds).containsExactly("AT")
            harness.scheduler.continuedIds.clear()
            val partialFile = harness.store.partialFileFor(file)
            assertThat(partialFile.readBytes()).isEqualTo(archive.copyOfRange(0, sliceBudget.toInt()))

            // Slice 2 gets an answer that would be the same again (an ignored Range, a wrong start, a
            // 4xx) or a full disk: no try follows. Connection errors do get one, see below.
            server.nextBehavior = ScriptedBehavior.THROW_IO_EXCEPTION
            assertThat(buildWorker(context, "AT", harness.repository, harness.scheduler).doWork())
                .isEqualTo(ListenableWorker.Result.success())
            assertThat(harness.scheduler.continuedIds).isEmpty()
            val failed = harness.repository.state.value.downloads["AT"]
            assertThat(failed?.phase).isEqualTo(OfflineDownloadPhase.FAILED)
            assertThat(failed?.failure).isEqualTo(OfflineDownloadFailure.CONNECTION)
            assertThat(failed?.writtenBytes).isEqualTo(sliceBudget)
            assertThat(partialFile.readBytes()).isEqualTo(archive.copyOfRange(0, sliceBudget.toInt()))

            // Retry recovers from the preserved prefix without re-fetching bytes 0..<sliceBudget.
            server.nextBehavior = ScriptedBehavior.NORMAL_SLICE
            harness.repository.retryDownload("AT")
            driveWorkerUntilIdle(context, "AT", harness)
            assertThat(server.recordedStartOffsets.drop(2).first()).isEqualTo(sliceBudget)
            assertThat(harness.repository.state.value.installed["AT"]?.country?.build).isEqualTo("20261117")
            assertThat(harness.archives.readBasemapTile(TileAddress(14, 8_770, 5_710))).isEqualTo(tileBytes)
        } finally {
            harness.archives.close()
        }
    }

    @Test
    fun workerRecoversOnTheSecondTryAfterAConnectionErrorFromTheBytesOnDisk() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val tileBytes = "austria-second-try".encodeToByteArray()
        val archive = PMTilesWriter.buildArchive(
            tiles = listOf(PMTilesWriter.TileSpec(z = 14, x = 8_770, y = 5_710, payload = tileBytes))
        )
        val austria = buildCountry("AT", "20261117", archive)
        val server = ScriptedCountryServer(
            manifest = OfflineCountryManifest(1, listOf(austria)),
            payloads = mapOf(austria.files.single().fileName to archive),
            ioDispatcher = dispatcher
        )
        val harness = createWorkerHarness(server, dispatcher, maxAttemptBytes = 1_000_000L)
        try {
            harness.repository.refreshCatalog()
            harness.repository.downloadCountry("AT")

            // The connection breaks off after some bytes: the run ends with the next one planned.
            server.nextBehavior = ScriptedBehavior.BREAK_OFF
            assertThat(buildWorker(context, "AT", harness.repository, harness.scheduler).doWork())
                .isEqualTo(ListenableWorker.Result.success())
            assertThat(harness.scheduler.continuedIds).containsExactly("AT")
            assertThat(harness.scheduler.continuedDelays).containsExactly(30_000L)
            val waiting = harness.repository.state.value.downloads.getValue("AT")
            assertThat(waiting.phase).isEqualTo(OfflineDownloadPhase.RETRYING)
            assertThat(waiting.failure).isNull()
            assertThat(waiting.writtenBytes).isEqualTo(BREAK_OFF_BYTES.toLong())

            server.nextBehavior = ScriptedBehavior.NORMAL_SLICE
            assertThat(driveWorkerUntilIdle(context, "AT", harness)).isEqualTo(1)
            assertThat(server.recordedStartOffsets).containsExactly(0L, BREAK_OFF_BYTES.toLong()).inOrder()
            assertThat(harness.repository.state.value.downloads).isEmpty()
            assertThat(harness.archives.readBasemapTile(TileAddress(14, 8_770, 5_710))).isEqualTo(tileBytes)
        } finally {
            harness.archives.close()
        }
    }

    @Test
    fun workerGivesUpAfterTheLastTryAndDoesNotLoop() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val archive = PMTilesWriter.buildArchive(
            tiles = listOf(
                PMTilesWriter.TileSpec(z = 14, x = 8_770, y = 5_710, payload = "gives-up".encodeToByteArray())
            )
        )
        val austria = buildCountry("AT", "20261117", archive)
        val server = ScriptedCountryServer(
            manifest = OfflineCountryManifest(1, listOf(austria)),
            payloads = mapOf(austria.files.single().fileName to archive),
            ioDispatcher = dispatcher
        )
        val harness = createWorkerHarness(server, dispatcher, maxAttemptBytes = 1_000_000L)
        try {
            harness.repository.refreshCatalog()
            harness.repository.downloadCountry("AT")
            server.nextBehavior = ScriptedBehavior.BREAK_OFF
            assertThat(buildWorker(context, "AT", harness.repository, harness.scheduler).doWork())
                .isEqualTo(ListenableWorker.Result.success())

            // Nothing answers any more. The first error and five tries, each after a longer wait.
            server.nextBehavior = ScriptedBehavior.NO_ANSWER
            assertThat(driveWorkerUntilIdle(context, "AT", harness)).isEqualTo(5)
            assertThat(harness.scheduler.continuedDelays)
                .containsExactly(30_000L, 60_000L, 120_000L, 240_000L, 480_000L)
                .inOrder()
            val failed = harness.repository.state.value.downloads.getValue("AT")
            assertThat(failed.phase).isEqualTo(OfflineDownloadPhase.FAILED)
            assertThat(failed.failure).isEqualTo(OfflineDownloadFailure.CONNECTION)
            assertThat(failed.writtenBytes).isEqualTo(BREAK_OFF_BYTES.toLong())

            // A request run again transfers nothing and plans nothing more.
            assertThat(driveWorkerUntilIdle(context, "AT", harness)).isEqualTo(1)
            assertThat(server.recordedStartOffsets).hasSize(6)

            // The hiker's own Try Again has its tries before it once more.
            harness.repository.retryDownload("AT")
            assertThat(buildWorker(context, "AT", harness.repository, harness.scheduler).doWork())
                .isEqualTo(ListenableWorker.Result.success())
            assertThat(harness.scheduler.continuedDelays.last()).isEqualTo(30_000L)
            assertThat(harness.scheduler.continuedDelays).hasSize(6)
        } finally {
            harness.archives.close()
        }
    }

    @Test
    fun workerFailsInsteadOfContinuingForeverWhenTransferMakesNoDiskProgress() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val archive = PMTilesWriter.buildArchive(
            tiles = listOf(
                PMTilesWriter.TileSpec(z = 14, x = 8_770, y = 5_710, payload = "no-progress".encodeToByteArray())
            )
        )
        val sliceBudget = 40L
        val austria = buildCountry("AT", "20261117", archive)
        val file = austria.files.single()
        val server = ScriptedCountryServer(
            manifest = OfflineCountryManifest(1, listOf(austria)),
            payloads = mapOf(file.fileName to archive),
            ioDispatcher = dispatcher
        )
        val harness = createWorkerHarness(server, dispatcher, maxAttemptBytes = sliceBudget)
        try {
            harness.repository.refreshCatalog()
            harness.repository.downloadCountry("AT")

            // Seed a usable prefix via slice 1.
            assertThat(buildWorker(context, "AT", harness.repository, harness.scheduler).doWork())
                .isEqualTo(ListenableWorker.Result.success())
            harness.scheduler.continuedIds.clear()

            // A server returning PARTIAL_SLICE with zero net growth on disk fails cleanly without continuing.
            server.nextBehavior = ScriptedBehavior.STALL_PARTIAL_SLICE
            assertThat(buildWorker(context, "AT", harness.repository, harness.scheduler).doWork())
                .isEqualTo(ListenableWorker.Result.success())
            assertThat(harness.scheduler.continuedIds).isEmpty()
            assertThat(harness.repository.state.value.downloads["AT"]?.phase).isEqualTo(OfflineDownloadPhase.FAILED)
            assertThat(harness.repository.state.value.downloads["AT"]?.failure)
                .isEqualTo(OfflineDownloadFailure.CONNECTION)

            // Same when a server returns INTERRUPTED with zero net growth while network policy is allowed.
            harness.repository.retryDownload("AT")
            server.nextBehavior = ScriptedBehavior.STALL_INTERRUPTED
            assertThat(buildWorker(context, "AT", harness.repository, harness.scheduler).doWork())
                .isEqualTo(ListenableWorker.Result.success())
            assertThat(harness.scheduler.continuedIds).isEmpty()
            assertThat(harness.repository.state.value.downloads["AT"]?.phase).isEqualTo(OfflineDownloadPhase.FAILED)
            assertThat(harness.repository.state.value.downloads["AT"]?.failure)
                .isEqualTo(OfflineDownloadFailure.CONNECTION)
        } finally {
            harness.archives.close()
        }
    }

    @Test
    fun failedUpdateFromRangeFailureOrBadDigestKeepsInstalledMapUsableUntilValidRetry() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val tileAddress = TileAddress(14, 8_770, 5_710)
        val v1Tile = "austria-v1-installed".encodeToByteArray()
        val v2Tile = "austria-v2-updated".encodeToByteArray()
        val v1Archive = PMTilesWriter.buildArchive(
            tiles = listOf(PMTilesWriter.TileSpec(z = 14, x = 8_770, y = 5_710, payload = v1Tile))
        )
        val v2Archive = PMTilesWriter.buildArchive(
            tiles = listOf(PMTilesWriter.TileSpec(z = 14, x = 8_770, y = 5_710, payload = v2Tile))
        )
        val v1Country = buildCountry("AT", "20261117", v1Archive)
        val v2Country = buildCountry("AT", "20261201", v2Archive)
        val server = ScriptedCountryServer(
            manifest = OfflineCountryManifest(1, listOf(v1Country)),
            payloads = mapOf("AT-20261117.pmtiles" to v1Archive, "AT-20261201.pmtiles" to v2Archive),
            ioDispatcher = dispatcher
        )
        val harness = createWorkerHarness(server, dispatcher, maxAttemptBytes = 40L)
        try {
            harness.repository.refreshCatalog()
            harness.repository.downloadCountry("AT")
            driveWorkerUntilIdle(context, "AT", harness)
            assertThat(harness.archives.readBasemapTile(tileAddress)).isEqualTo(v1Tile)

            // Offer v2 update, fail slice 2 on range/EOF error: installed v1 map stays intact and usable.
            server.manifest = OfflineCountryManifest(1, listOf(v2Country))
            harness.repository.refreshCatalog()
            harness.repository.downloadCountry("AT")
            assertThat(buildWorker(context, "AT", harness.repository, harness.scheduler).doWork())
                .isEqualTo(ListenableWorker.Result.success())
            harness.scheduler.continuedIds.clear()
            server.nextBehavior = ScriptedBehavior.THROW_IO_EXCEPTION
            assertThat(buildWorker(context, "AT", harness.repository, harness.scheduler).doWork())
                .isEqualTo(ListenableWorker.Result.success())
            assertThat(harness.scheduler.continuedIds).isEmpty()
            assertThat(harness.repository.state.value.downloads["AT"]?.failure)
                .isEqualTo(OfflineDownloadFailure.CONNECTION)
            assertThat(harness.repository.state.value.installed["AT"]?.country?.build).isEqualTo("20261117")
            assertThat(harness.archives.readBasemapTile(tileAddress)).isEqualTo(v1Tile)

            // Corrupt bytes on retry fail SHA-256 verification before install; v1 map remains usable.
            val corruptedV2 = v2Archive.copyOf().apply { this[size - 1] = (this[size - 1].toInt() xor 0xFF).toByte() }
            server.payloads["AT-20261201.pmtiles"] = corruptedV2
            server.nextBehavior = ScriptedBehavior.NORMAL_SLICE
            harness.repository.retryDownload("AT")
            driveWorkerUntilIdle(context, "AT", harness)
            assertThat(harness.repository.state.value.downloads["AT"]?.phase).isEqualTo(OfflineDownloadPhase.FAILED)
            assertThat(harness.repository.state.value.downloads["AT"]?.failure)
                .isEqualTo(OfflineDownloadFailure.DAMAGED)
            assertThat(harness.repository.state.value.installed["AT"]?.country?.build).isEqualTo("20261117")
            assertThat(harness.archives.readBasemapTile(tileAddress)).isEqualTo(v1Tile)

            // Valid retry completes verification and installs v2.
            server.payloads["AT-20261201.pmtiles"] = v2Archive
            harness.repository.retryDownload("AT")
            driveWorkerUntilIdle(context, "AT", harness)
            assertThat(harness.repository.state.value.installed["AT"]?.country?.build).isEqualTo("20261201")
            assertThat(harness.archives.readBasemapTile(tileAddress)).isEqualTo(v2Tile)
        } finally {
            harness.archives.close()
        }
    }

    @Test
    fun workManagerSchedulerTracksUniqueWorkStatesAndOperations() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().build(),
            WorkManagerTestInitHelper.ExecutorsMode.USE_TIME_BASED_SCHEDULING
        )
        try {
            val scheduler = WorkManagerOfflineCountryDownloadScheduler(context)
            assertThat(scheduler.workState("AT")).isEqualTo(OfflineDownloadWorkState.MISSING)

            assertThat(scheduler.enqueue("AT")).isEqualTo(OfflineDownloadEnqueueResult.ENQUEUED)
            assertThat(scheduler.workState("AT")).isEqualTo(OfflineDownloadWorkState.ENQUEUED)

            assertThat(scheduler.enqueueContinuation("AT")).isEqualTo(OfflineDownloadEnqueueResult.ENQUEUED)
            assertThat(scheduler.workState("AT")).isEqualTo(OfflineDownloadWorkState.ENQUEUED)

            scheduler.cancel("AT")
            assertThat(scheduler.workState("AT")).isEqualTo(OfflineDownloadWorkState.CANCELLED)
        } finally {
            WorkManagerTestInitHelper.closeWorkDatabase()
        }
    }

    @Test
    fun failedContinuationMarksDownloadRecoverablePreservesPartialAndCompletesOnRetry() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val tileBytes = "austria-continuation-failure".encodeToByteArray()
        val archive = PMTilesWriter.buildArchive(
            tiles = listOf(PMTilesWriter.TileSpec(z = 14, x = 8_770, y = 5_710, payload = tileBytes))
        )
        val sliceBudget = 40L
        val austria = buildCountry("AT", "20261117", archive)
        val file = austria.files.single()
        val server = ScriptedCountryServer(
            manifest = OfflineCountryManifest(1, listOf(austria)),
            payloads = mapOf(file.fileName to archive),
            ioDispatcher = dispatcher
        )
        val harness = createWorkerHarness(server, dispatcher, maxAttemptBytes = sliceBudget)
        try {
            harness.repository.refreshCatalog()
            harness.repository.downloadCountry("AT")

            // Slice 1 writes partial bytes, but WorkManager rejects the continuation enqueue.
            harness.scheduler.nextContinuationResult = OfflineDownloadEnqueueResult.FAILED
            assertThat(buildWorker(context, "AT", harness.repository, harness.scheduler).doWork())
                .isEqualTo(ListenableWorker.Result.failure())

            val failed = harness.repository.state.value.downloads["AT"]
            assertThat(failed?.phase).isEqualTo(OfflineDownloadPhase.FAILED)
            assertThat(failed?.failure).isEqualTo(OfflineDownloadFailure.CONNECTION)
            assertThat(failed?.writtenBytes).isEqualTo(sliceBudget)
            val partialFile = harness.store.partialFileFor(file)
            assertThat(partialFile.readBytes()).isEqualTo(archive.copyOfRange(0, sliceBudget.toInt()))

            // Retry recovers from the preserved partial bytes once continuation succeeds.
            harness.scheduler.nextContinuationResult = OfflineDownloadEnqueueResult.ENQUEUED
            harness.repository.retryDownload("AT")
            driveWorkerUntilIdle(context, "AT", harness)
            assertThat(server.recordedStartOffsets.drop(1).first()).isEqualTo(sliceBudget)
            assertThat(harness.repository.state.value.installed["AT"]?.country?.build).isEqualTo("20261117")
            assertThat(harness.archives.readBasemapTile(TileAddress(14, 8_770, 5_710))).isEqualTo(tileBytes)
        } finally {
            harness.archives.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun delayedContinuationEnqueueHonorsCancellationAndNewerBuild() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val v1Archive = PMTilesWriter.buildArchive(
            listOf(PMTilesWriter.TileSpec(z = 14, x = 8_770, y = 5_710, payload = "v1".encodeToByteArray()))
        )
        val v2Archive = PMTilesWriter.buildArchive(
            listOf(PMTilesWriter.TileSpec(z = 14, x = 8_770, y = 5_710, payload = "v2".encodeToByteArray()))
        )
        val v1Country = buildCountry("AT", "20261117", v1Archive)
        val v2Country = buildCountry("AT", "20261201", v2Archive)
        val server = ScriptedCountryServer(
            manifest = OfflineCountryManifest(1, listOf(v1Country)),
            payloads = mapOf("AT-20261117.pmtiles" to v1Archive, "AT-20261201.pmtiles" to v2Archive),
            ioDispatcher = dispatcher
        )
        val harness = createWorkerHarness(server, dispatcher, maxAttemptBytes = 40L)
        try {
            harness.repository.refreshCatalog()
            harness.repository.downloadCountry("AT")

            // Part 1: Cancellation while the continuation is delayed waits for it, then cancels the chain.
            val cancelsBefore = harness.scheduler.cancelledIds.size
            assertThat(cancelDuringDelayedContinuation(context, harness, OfflineDownloadEnqueueResult.ENQUEUED))
                .isEqualTo(ListenableWorker.Result.success())
            assertThat(harness.repository.state.value.downloads).isEmpty()
            assertThat(harness.scheduler.cancelledIds.size).isEqualTo(cancelsBefore + 1)
            assertThat(harness.scheduler.workState("AT")).isEqualTo(OfflineDownloadWorkState.CANCELLED)

            // Part 2: A delayed continuation that fails while cancellation waits leaves nothing behind.
            harness.scheduler.onEnqueueContinuation = null
            harness.repository.downloadCountry("AT")
            assertThat(cancelDuringDelayedContinuation(context, harness, OfflineDownloadEnqueueResult.FAILED))
                .isEqualTo(ListenableWorker.Result.failure())
            assertThat(harness.repository.state.value.downloads).isEmpty()

            // Part 3: A v1 worker continuing after v2 started submits nothing and leaves v2's chain alone.
            harness.scheduler.onEnqueueContinuation = null
            harness.repository.downloadCountry("AT")
            val v1AttemptId = harness.repository.state.value.downloads.getValue("AT").attemptId
            harness.repository.cancelDownload("AT")
            server.manifest = OfflineCountryManifest(1, listOf(v2Country))
            harness.repository.refreshCatalog()
            harness.repository.downloadCountry("AT")
            harness.scheduler.continuedIds.clear()
            val stale = harness.repository.continueScheduledDownload("AT", v1AttemptId) {
                harness.scheduler.enqueueContinuation("AT")
            }
            assertThat(stale).isNull()
            assertThat(harness.scheduler.continuedIds).isEmpty()
            val live = harness.repository.state.value.downloads["AT"]
            assertThat(live?.country?.build).isEqualTo("20261201")
            assertThat(live?.phase).isEqualTo(OfflineDownloadPhase.DOWNLOADING)
            assertThat(harness.scheduler.workState("AT")).isEqualTo(OfflineDownloadWorkState.ENQUEUED)

            driveWorkerUntilIdle(context, "AT", harness)
            assertThat(harness.repository.state.value.installed["AT"]?.country?.build).isEqualTo("20261201")
        } finally {
            harness.archives.close()
        }
    }

    /** Cancels AT while its worker's continuation is delayed, then lets it resolve as [outcome]. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun TestScope.cancelDuringDelayedContinuation(
        context: Context,
        harness: WorkerHarness,
        outcome: OfflineDownloadEnqueueResult
    ): ListenableWorker.Result {
        val (entered, release) = gateContinuationEnqueue(harness.scheduler)
        val workerJob = async { buildWorker(context, "AT", harness.repository, harness.scheduler).doWork() }
        entered.await()
        val cancelJob = async { harness.repository.cancelDownload("AT") }
        runCurrent()
        release.complete(outcome)
        val result = workerJob.await()
        cancelJob.await()
        return result
    }

    private fun gateContinuationEnqueue(
        scheduler: StubScheduler
    ): Pair<CompletableDeferred<Unit>, CompletableDeferred<OfflineDownloadEnqueueResult>> {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<OfflineDownloadEnqueueResult>()
        scheduler.onEnqueueContinuation = {
            entered.complete(Unit)
            release.await()
        }
        return entered to release
    }

    private suspend fun driveWorkerUntilIdle(
        context: Context,
        countryId: String,
        harness: WorkerHarness,
        maxRuns: Int = 20
    ): Int {
        var runs = 0
        do {
            harness.scheduler.continuedIds.clear()
            assertThat(buildWorker(context, countryId, harness.repository, harness.scheduler).doWork())
                .isEqualTo(ListenableWorker.Result.success())
            runs++
            assertThat(runs).isLessThan(maxRuns)
        } while (harness.scheduler.continuedIds.isNotEmpty())
        return runs
    }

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

    private fun createWorkerHarness(
        server: ScriptedCountryServer,
        dispatcher: CoroutineDispatcher,
        maxAttemptBytes: Long
    ): WorkerHarness {
        val store = OfflineCountryStore(File(tempFolder.root, "OfflineCountries"))
        val scheduler = StubScheduler()
        val policy = AlwaysAllowedPolicy()
        val archives = OfflineCountryArchives()
        val executor = OfflineCountryDownloadExecutor(store, server, policy, TestClock(100_000L), dispatcher).apply {
            this.maxAttemptBytes = maxAttemptBytes
        }
        val repository = DefaultOfflineCountryRepository(
            store = store,
            server = server,
            scheduler = scheduler,
            tileNetworkPolicy = policy,
            userSettingsRepository = InMemorySettingsRepo(),
            executor = executor,
            reconciler = OfflineCountryReconciler(
                store = store,
                archives = archives,
                launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
                ioDispatcher = dispatcher
            ),
            applicationScope = CoroutineScope(dispatcher),
            ioDispatcher = dispatcher
        )
        return WorkerHarness(store, scheduler, archives, repository)
    }

    private fun buildWorker(
        context: Context,
        countryId: String,
        repo: OfflineCountryRepository,
        scheduler: OfflineCountryDownloadScheduler
    ): OfflineCountryDownloadWorker = TestListenableWorkerBuilder<OfflineCountryDownloadWorker>(context)
        .setInputData(
            workDataOf(
                OfflineCountryDownloadWorker.KEY_COUNTRY_ID to countryId,
                OfflineCountryDownloadWorker.KEY_TRY_AT to (scheduler as? StubScheduler)?.nextTryAt
            )
        )
        .setWorkerFactory(
            object : WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: WorkerParameters
                ): ListenableWorker = OfflineCountryDownloadWorker(appContext, workerParameters, repo, scheduler)
            }
        )
        .build()

    private class WorkerHarness(
        val store: OfflineCountryStore,
        val scheduler: StubScheduler,
        val archives: OfflineCountryArchives,
        val repository: DefaultOfflineCountryRepository
    )

    private enum class ScriptedBehavior {
        NORMAL_SLICE,
        THROW_IO_EXCEPTION,
        BREAK_OFF,
        NO_ANSWER,
        STALL_PARTIAL_SLICE,
        STALL_INTERRUPTED
    }

    private class ScriptedCountryServer(
        var manifest: OfflineCountryManifest,
        payloads: Map<String, ByteArray>,
        private val ioDispatcher: CoroutineDispatcher
    ) : OfflineCountryServer {
        val payloads = payloads.toMutableMap()
        val recordedStartOffsets = mutableListOf<Long>()
        var nextBehavior: ScriptedBehavior = ScriptedBehavior.NORMAL_SLICE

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
        ): OfflineFileTransferStatus = withContext(ioDispatcher) {
            val bytes = payloads.getValue(file.fileName)
            partialFile.parentFile?.mkdirs()
            val existing = if (partialFile.isFile) partialFile.length().toInt().coerceAtMost(bytes.size) else 0
            recordedStartOffsets.add(existing.toLong())
            when (nextBehavior) {
                ScriptedBehavior.THROW_IO_EXCEPTION ->
                    throw IOException("Rejected unusable range response for ${file.fileName}")

                ScriptedBehavior.BREAK_OFF -> {
                    partialFile.appendBytes(bytes.copyOfRange(existing, existing + BREAK_OFF_BYTES))
                    onProgress((existing + BREAK_OFF_BYTES).toLong())
                    throw OfflineConnectionException("Connection reset")
                }

                ScriptedBehavior.NO_ANSWER -> throw OfflineConnectionException("Failed to connect")

                ScriptedBehavior.STALL_PARTIAL_SLICE -> {
                    if (existing > 0) partialFile.writeBytes(bytes.copyOfRange(0, existing))
                    onProgress(existing.toLong())
                    OfflineFileTransferStatus.PARTIAL_SLICE
                }

                ScriptedBehavior.STALL_INTERRUPTED -> OfflineFileTransferStatus.INTERRUPTED

                ScriptedBehavior.NORMAL_SLICE -> {
                    val budget = maxBytesToTransfer?.toInt()?.coerceAtLeast(1) ?: (bytes.size - existing)
                    val targetEnd = (existing + budget).coerceAtMost(bytes.size)
                    if (!shouldContinue()) return@withContext OfflineFileTransferStatus.INTERRUPTED
                    partialFile.appendBytes(bytes.copyOfRange(existing, targetEnd))
                    onProgress(targetEnd.toLong())
                    if (targetEnd < bytes.size) {
                        OfflineFileTransferStatus.PARTIAL_SLICE
                    } else {
                        destinationFile.parentFile?.mkdirs()
                        destinationFile.delete()
                        partialFile.renameTo(destinationFile)
                        OfflineFileTransferStatus.COMPLETE
                    }
                }
            }
        }
    }

    private class AlwaysAllowedPolicy : TileNetworkPolicy {
        private val state = MutableStateFlow(
            TileNetworkConditions(
                isOnline = true,
                isMetered = false,
                isDataSaverEnabled = false,
                isPowerSaveMode = false,
                thermalSeverity = ThermalSeverity.NOMINAL
            )
        )
        override val conditions: StateFlow<TileNetworkConditions> = state.asStateFlow()
        override val allowsInteractiveRequests: StateFlow<Boolean> = MutableStateFlow(true)
        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, state.value)
    }

    private class StubScheduler : OfflineCountryDownloadScheduler {
        val enqueuedIds = mutableListOf<String>()
        val continuedIds = mutableListOf<String>()
        val continuedDelays = mutableListOf<Long>()
        var nextTryAt: Long? = null
        val cancelledIds = mutableListOf<String>()
        val workStates = mutableMapOf<String, OfflineDownloadWorkState>()
        var nextEnqueueResult: OfflineDownloadEnqueueResult = OfflineDownloadEnqueueResult.ENQUEUED
        var nextContinuationResult: OfflineDownloadEnqueueResult = OfflineDownloadEnqueueResult.ENQUEUED
        var onEnqueueContinuation: (suspend (String) -> OfflineDownloadEnqueueResult)? = null

        override suspend fun enqueue(countryId: String): OfflineDownloadEnqueueResult {
            enqueuedIds.add(countryId)
            val result = nextEnqueueResult
            if (result == OfflineDownloadEnqueueResult.ENQUEUED) {
                workStates[countryId] = OfflineDownloadWorkState.ENQUEUED
            }
            return result
        }

        override suspend fun enqueueContinuation(
            countryId: String,
            delayMillis: Long,
            tryAtEpochMillis: Long?
        ): OfflineDownloadEnqueueResult {
            continuedIds.add(countryId)
            continuedDelays.add(delayMillis)
            nextTryAt = tryAtEpochMillis
            val result = onEnqueueContinuation?.invoke(countryId) ?: nextContinuationResult
            if (result == OfflineDownloadEnqueueResult.ENQUEUED) {
                workStates[countryId] = OfflineDownloadWorkState.ENQUEUED
            } else {
                workStates[countryId] = OfflineDownloadWorkState.FAILED
            }
            return result
        }

        override suspend fun workState(countryId: String): OfflineDownloadWorkState =
            workStates[countryId] ?: OfflineDownloadWorkState.MISSING

        override suspend fun cancel(countryId: String) {
            cancelledIds.add(countryId)
            workStates[countryId] = OfflineDownloadWorkState.CANCELLED
        }
    }

    private class StubOfflineRepository(var nextResult: OfflineDownloadExecutionResult) : OfflineCountryRepository {
        override val state: StateFlow<OfflineCountriesState> = MutableStateFlow(OfflineCountriesState())
        val executedIds = mutableListOf<String>()
        override suspend fun start() = Unit
        override suspend fun refreshCatalog() = Unit
        override suspend fun downloadCountry(countryId: String) = Unit
        override suspend fun retryDownload(countryId: String) = Unit
        override suspend fun repairCountry(countryId: String) = Unit
        override suspend fun cancelDownload(countryId: String) = OfflineRemovalOutcome.NothingToRemove
        override suspend fun deleteCountry(countryId: String) = OfflineRemovalOutcome.NothingToRemove
        override suspend fun setIncludesDetail(enabled: Boolean) = true
        override suspend fun setIncludesElevation(enabled: Boolean) = true
        override suspend fun extendCountry(countryId: String) = Unit
        override suspend fun trimCountry(countryId: String) = OfflineRemovalOutcome.NothingToRemove
        override suspend fun retryRemoval(removal: OfflineRemoval) = OfflineRemovalOutcome.NothingToRemove
        override suspend fun runScheduledDownloadStep(
            countryId: String,
            waitedForTryAt: Long?
        ): OfflineDownloadExecutionStep {
            executedIds.add(countryId)
            return OfflineDownloadExecutionStep(nextResult, state.value.downloads[countryId]?.attemptId)
        }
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

    private companion object {
        const val BREAK_OFF_BYTES = 16
    }
}
