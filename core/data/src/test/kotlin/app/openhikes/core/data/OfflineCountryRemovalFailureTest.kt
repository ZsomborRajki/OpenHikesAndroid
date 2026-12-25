package app.openhikes.core.data

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.offline.OfflineCountryDigest
import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.common.offline.OfflineStoreList
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineCountryManifest
import app.openhikes.core.model.OfflineDownloadPhase
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.OfflineRemovalKind
import app.openhikes.core.model.ThermalSeverity
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.retryOf
import app.openhikes.core.network.OfflineCountryServer
import app.openhikes.core.network.OfflineFileTransferStatus
import app.openhikes.core.network.TileNetworkPolicy
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.pmtiles.PMTilesWriter
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * *Cancel Download*, *Delete* and *Remove …* against a real store whose index or list of downloads
 * under way can be refused, as a full disk refuses the temporary file each is written through: a
 * refused removal says so, changes nothing on disk or on screen, and a Try Again later removes the
 * same files or fewer, never what changed since.
 */
class OfflineCountryRemovalFailureTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val atBasemapTile = "austria-z14".encodeToByteArray()
    private val atBasemap = archive(z = 14, x = AT_X, y = TILE_Y, payload = atBasemapTile)
    private val atDetail = archive(z = 15, x = AT_X * 2, y = TILE_Y * 2, payload = "austria-z15".encodeToByteArray())
    private val atElevation = archive(z = 12, x = AT_X / 4, y = TILE_Y / 4, payload = "at-heights".encodeToByteArray())
    private val deBasemapTile = "germany-z14".encodeToByteArray()
    private val deBasemap = archive(z = 14, x = DE_X, y = TILE_Y, payload = deBasemapTile)
    private val austria = country("AT", BUILD, atBasemap, atDetail, atElevation)
    private val germany = country("DE", BUILD, deBasemap)

    @Test
    fun refusedDeleteKeepsTheAreaCountedOpenAndOfferedUntilTryAgainDeletesOnlyIt() = runTest {
        val harness = harness(listOf(austria, germany))
        val repo = harness.repository
        repo.refreshCatalog()
        install(repo, "AT")
        val atFiles = repo.state.value.installed.getValue("AT").files
        val bytesBefore = repo.state.value.installedByteCount

        harness.refuse(INDEX)
        val outcome = repo.deleteCountry("AT")

        assertThat(outcome).isInstanceOf(OfflineRemovalOutcome.Failed::class.java)
        val failed = (outcome as OfflineRemovalOutcome.Failed).removal
        assertThat(failed.kind).isEqualTo(OfflineRemovalKind.DELETE_COUNTRY)
        assertThat(repo.state.value.installed.keys).containsExactly("AT")
        assertThat(repo.state.value.installedByteCount).isEqualTo(bytesBefore)
        assertThat(atFiles.all { harness.store.fileFor(it).isFile }).isTrue()
        assertThat(harness.archives.readBasemapTile(AT_TILE)).isEqualTo(atBasemapTile)
        // A start in between, as after process death, finds Austria still owned and sweeps none of it.
        val restarted = harness.newRepository(OfflineCountryArchives())
        restarted.start()
        assertThat(restarted.state.value.installed.keys).containsExactly("AT")
        assertThat(atFiles.all { harness.store.fileFor(it).isFile }).isTrue()

        // Germany comes down meanwhile; Try Again deletes Austria and nothing of Germany.
        harness.allow(INDEX)
        install(repo, "DE")
        assertThat(repo.retryRemoval(failed)).isEqualTo(OfflineRemovalOutcome.Removed)

        assertThat(repo.state.value.installed.keys).containsExactly("DE")
        assertThat(atFiles.none { harness.store.fileFor(it).exists() }).isTrue()
        assertThat(harness.archives.readBasemapTile(AT_TILE)).isNull()
        assertThat(harness.archives.readBasemapTile(DE_TILE)).isEqualTo(deBasemapTile)
        assertThat(harness.indexIds()).containsExactly("DE")
        assertThat(repo.retryRemoval(failed)).isEqualTo(OfflineRemovalOutcome.NothingToRemove)
    }

    @Test
    fun refusedRemovalOfBothExtrasKeepsBothAndTryAgainRemovesOnlyThoseStillOffered() = runTest {
        val harness = harness(listOf(austria, germany))
        val repo = harness.repository
        repo.refreshCatalog()
        install(repo, "AT")
        repo.setIncludesDetail(false)
        repo.setIncludesElevation(false)
        val bytesBefore = repo.state.value.installedByteCount
        val detailFile = austria.files.single { it.role == OfflineFileRole.DETAIL }
        val elevationFile = austria.files.single { it.role == OfflineFileRole.ELEVATION }

        harness.refuse(INDEX)
        val outcome = repo.trimCountry("AT") as OfflineRemovalOutcome.Failed

        assertThat(outcome.removal.installed?.roles).containsExactly(OfflineFileRole.DETAIL, OfflineFileRole.ELEVATION)
        val record = repo.state.value.installed.getValue("AT")
        assertThat(record.hasDetail).isTrue()
        assertThat(record.hasElevation).isTrue()
        assertThat(repo.state.value.installedByteCount).isEqualTo(bytesBefore)
        assertThat(repo.state.value.removal("AT")?.files).containsExactly(detailFile, elevationFile)
        assertThat(harness.store.fileFor(detailFile).isFile).isTrue()
        assertThat(harness.store.fileFor(elevationFile).isFile).isTrue()

        // Elevation Data is switched back on meanwhile, and Germany comes down.
        harness.allow(INDEX)
        repo.setIncludesElevation(true)
        install(repo, "DE")
        assertThat(repo.retryRemoval(outcome.removal)).isEqualTo(OfflineRemovalOutcome.Removed)

        val trimmed = repo.state.value.installed.getValue("AT")
        assertThat(trimmed.hasDetail).isFalse()
        assertThat(trimmed.hasElevation).isTrue()
        assertThat(harness.store.fileFor(detailFile).exists()).isFalse()
        assertThat(harness.store.fileFor(elevationFile).isFile).isTrue()
        assertThat(repo.state.value.installed.keys).containsExactly("AT", "DE")
        assertThat(repo.retryRemoval(outcome.removal)).isEqualTo(OfflineRemovalOutcome.NothingToRemove)
    }

    @Test
    fun refusedCancelLeavesTheDownloadRunningUntilTryAgainCancelsOnlyIt() = runTest {
        val harness = harness(listOf(austria, germany))
        val repo = harness.repository
        repo.refreshCatalog()
        repo.downloadCountry("AT")
        val partial = harness.store.partialFileFor(austria.files.first()).apply {
            parentFile?.mkdirs()
            writeBytes(atBasemap.copyOf(16))
        }

        harness.refuse(PENDING)
        val outcome = repo.cancelDownload("AT") as OfflineRemovalOutcome.Failed

        assertThat(outcome.removal.kind).isEqualTo(OfflineRemovalKind.CANCEL_DOWNLOAD)
        assertThat(repo.state.value.downloads.getValue("AT").phase).isEqualTo(OfflineDownloadPhase.DOWNLOADING)
        assertThat(harness.scheduler.cancelledIds).isEmpty()
        assertThat(partial.isFile).isTrue()
        assertThat(harness.pendingIds()).containsExactly("AT")

        // Germany starts downloading meanwhile; Try Again stops Austria's download alone.
        harness.allow(PENDING)
        repo.downloadCountry("DE")
        assertThat(repo.retryRemoval(outcome.removal)).isEqualTo(OfflineRemovalOutcome.Removed)

        assertThat(repo.state.value.downloads.keys).containsExactly("DE")
        assertThat(harness.scheduler.cancelledIds).containsExactly("AT")
        assertThat(partial.exists()).isFalse()
        assertThat(harness.pendingIds()).containsExactly("DE")
    }

    @Test
    fun tryAgainTouchesNothingOnceTheDownloadHasFinished() = runTest {
        val harness = harness(listOf(austria))
        val repo = harness.repository
        repo.refreshCatalog()
        repo.downloadCountry("AT")
        harness.refuse(PENDING)
        val outcome = repo.cancelDownload("AT") as OfflineRemovalOutcome.Failed

        // The download it failed to stop lands.
        assertThat(repo.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
        harness.allow(PENDING)

        assertThat(repo.retryRemoval(outcome.removal)).isEqualTo(OfflineRemovalOutcome.NothingToRemove)
        assertThat(repo.state.value.installed.keys).containsExactly("AT")
        assertThat(austria.files.all { harness.store.fileFor(it).isFile }).isTrue()
        assertThat(harness.scheduler.cancelledIds).isEmpty()
    }

    @Test
    fun tryAgainDeletesNothingOnceANewerBuildIsInstalled() = runTest {
        val harness = harness(listOf(austria))
        val repo = harness.repository
        repo.refreshCatalog()
        install(repo, "AT")
        harness.refuse(INDEX)
        val outcome = repo.deleteCountry("AT") as OfflineRemovalOutcome.Failed
        harness.allow(INDEX)

        val newer = country("AT", NEWER_BUILD, atBasemap, atDetail, atElevation)
        harness.server.manifest = OfflineCountryManifest(version = 1, countries = listOf(newer))
        repo.refreshCatalog()
        install(repo, "AT")
        assertThat(repo.state.value.installed.getValue("AT").country.build).isEqualTo(NEWER_BUILD)

        assertThat(repo.retryRemoval(outcome.removal)).isEqualTo(OfflineRemovalOutcome.NothingToRemove)
        assertThat(repo.state.value.installed.getValue("AT").country.build).isEqualTo(NEWER_BUILD)
        assertThat(newer.files.all { harness.store.fileFor(it).isFile }).isTrue()
    }

    @Test
    fun refusedDeleteThatStoppedAnUpdateKeepsTheAreaAndOffersTheUpdateAgain() = runTest {
        val harness = harness(listOf(austria))
        val repo = harness.repository
        repo.refreshCatalog()
        install(repo, "AT")
        val atFiles = repo.state.value.installed.getValue("AT").files
        val newer = country("AT", NEWER_BUILD, atBasemap, atDetail, atElevation)
        harness.server.manifest = OfflineCountryManifest(version = 1, countries = listOf(newer))
        repo.refreshCatalog()
        repo.downloadCountry("AT")
        assertThat(repo.state.value.downloads.getValue("AT").country.build).isEqualTo(NEWER_BUILD)

        // The list of downloads under way can be written, the index cannot: the update stops first.
        harness.refuse(INDEX)
        val outcome = repo.deleteCountry("AT") as OfflineRemovalOutcome.Failed

        // What is left to do is the area alone: the update is already stopped.
        assertThat(outcome.removal.installed?.build).isEqualTo(BUILD)
        assertThat(outcome.removal.download).isNull()
        assertThat(repo.state.value.downloads).isEmpty()
        assertThat(harness.scheduler.cancelledIds).containsExactly("AT")
        assertThat(repo.state.value.installed.getValue("AT").country.build).isEqualTo(BUILD)
        assertThat(atFiles.all { harness.store.fileFor(it).isFile }).isTrue()
        assertThat(harness.archives.readBasemapTile(AT_TILE)).isEqualTo(atBasemapTile)
        // The row offers the update again, and it can be started again.
        assertThat(repo.state.value.hasUpdate(newer)).isTrue()
        assertThat(repo.state.value.retryOf(outcome.removal)).isNotNull()

        harness.allow(INDEX)
        repo.downloadCountry("AT")
        assertThat(repo.state.value.downloads.getValue("AT").country.build).isEqualTo(NEWER_BUILD)
        // Starting the update again drops the failed delete: an old Try Again stops nothing and deletes nothing.
        assertThat(repo.state.value.retryOf(outcome.removal)).isNull()
        assertThat(repo.retryRemoval(outcome.removal)).isEqualTo(OfflineRemovalOutcome.NothingToRemove)
        assertThat(repo.state.value.downloads.keys).containsExactly("AT")
        assertThat(repo.state.value.installed.keys).containsExactly("AT")
    }

    @Test
    fun filesARemovalLeftBehindWhenTheProcessEndedAreSweptAtTheNextStart() = runTest {
        val harness = harness(listOf(austria, germany))
        val repo = harness.repository
        repo.refreshCatalog()
        install(repo, "AT")
        repo.downloadCountry("DE")
        val atFiles = austria.files
        val dePartial = harness.store.partialFileFor(germany.files.single()).apply {
            parentFile?.mkdirs()
            writeBytes(deBasemap.copyOf(16))
        }

        // Both lists were written, and the process ended before any file was deleted.
        harness.store.writeInstalled(emptyList())
        harness.store.writePending(emptyList())
        val restarted = harness.newRepository(OfflineCountryArchives())
        restarted.start()

        assertThat(restarted.state.value.installed).isEmpty()
        assertThat(restarted.state.value.downloads).isEmpty()
        assertThat(atFiles.none { harness.store.fileFor(it).exists() }).isTrue()
        assertThat(dePartial.exists()).isFalse()
    }

    private suspend fun install(repo: DefaultOfflineCountryRepository, countryId: String) {
        repo.downloadCountry(countryId)
        assertThat(repo.runScheduledDownloadStep(countryId).result).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
    }

    private fun TestScope.harness(countries: List<OfflineCountry>): Harness {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val payloads = (countries + country("AT", NEWER_BUILD, atBasemap, atDetail, atElevation))
            .flatMap { it.files }
            .associate { file ->
                file.fileName to when (file.role) {
                    OfflineFileRole.DETAIL -> atDetail
                    OfflineFileRole.ELEVATION -> atElevation
                    else -> if (file.fileName.startsWith("DE")) deBasemap else atBasemap
                }
            }
        return Harness(
            store = OfflineCountryStore(File(tempFolder.root, OfflineCountryStore.DIRECTORY_NAME)),
            server = StubServer(OfflineCountryManifest(version = 1, countries = countries), payloads),
            dispatcher = dispatcher
        )
    }

    private fun archive(z: Int, x: Int, y: Int, payload: ByteArray): ByteArray = PMTilesWriter.buildArchive(
        tiles = listOf(PMTilesWriter.TileSpec(z = z, x = x, y = y, payload = payload))
    )

    private fun country(
        id: String,
        build: String,
        basemap: ByteArray,
        detail: ByteArray? = null,
        elevation: ByteArray? = null
    ): OfflineCountry = OfflineCountry(
        id = id,
        build = build,
        schema = 4,
        bounds = OfflineBounds(9.0, 45.0, 18.0, 49.5),
        files = listOfNotNull(
            countryFile(OfflineFileRole.BASEMAP, "countries/$id-$build.pmtiles", basemap, 0, 14),
            detail?.let { countryFile(OfflineFileRole.DETAIL, "countries/$id-detail-$build.pmtiles", it, 15, 15) },
            elevation?.let {
                countryFile(OfflineFileRole.ELEVATION, "countries/$id-elevation-$build.pmtiles", it, 12, 12)
            }
        )
    )

    private fun countryFile(role: OfflineFileRole, path: String, bytes: ByteArray, minZoom: Int, maxZoom: Int) =
        OfflineCountryFile(
            role = role,
            path = path,
            byteCount = bytes.size.toLong(),
            sha256 = OfflineCountryDigest.sha256Hex(bytes),
            minimumZoom = minZoom,
            maximumZoom = maxZoom
        )

    private class Harness(val store: OfflineCountryStore, val server: StubServer, val dispatcher: CoroutineDispatcher) {
        val scheduler = RecordingScheduler()
        val archives = OfflineCountryArchives()
        private val policy = StaticPolicy()
        private val settings = FakeUserSettingsRepository()
        val repository = newRepository(archives)

        fun newRepository(archives: OfflineCountryArchives): DefaultOfflineCountryRepository =
            DefaultOfflineCountryRepository(
                store = store,
                server = server,
                scheduler = scheduler,
                tileNetworkPolicy = policy,
                userSettingsRepository = settings,
                executor = OfflineCountryDownloadExecutor(store, server, policy, TestClock(100_000L), dispatcher),
                reconciler = OfflineCountryReconciler(
                    store = store,
                    archives = archives,
                    launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
                    ioDispatcher = dispatcher
                ),
                applicationScope = CoroutineScope(dispatcher),
                ioDispatcher = dispatcher
            )

        /**
         * Puts a folder where the list's temporary file goes, so writing it fails as on a full disk,
         * while the list on disk stays readable.
         */
        fun refuse(list: String) {
            File(store.directory, "$list.tmp").apply {
                mkdirs()
                File(this, "blocker").createNewFile()
            }
        }

        fun allow(list: String) {
            File(store.directory, "$list.tmp").deleteRecursively()
        }

        fun indexIds(): List<String> =
            (OfflineCountryStore(store.directory).readIndex() as OfflineStoreList.Holding).items.map { it.country.id }

        fun pendingIds(): List<String> =
            (OfflineCountryStore(store.directory).readPending() as OfflineStoreList.Holding).items.map { it.country.id }
    }

    private class StubServer(var manifest: OfflineCountryManifest, private val payloads: Map<String, ByteArray>) :
        OfflineCountryServer {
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
            val bytes = payloads.getValue(file.fileName)
            partialFile.delete()
            destinationFile.parentFile?.mkdirs()
            destinationFile.writeBytes(bytes)
            onProgress(bytes.size.toLong())
            return OfflineFileTransferStatus.COMPLETE
        }
    }

    private class RecordingScheduler : OfflineCountryDownloadScheduler {
        val cancelledIds = mutableListOf<String>()

        override suspend fun enqueue(countryId: String) = OfflineDownloadEnqueueResult.ENQUEUED

        override suspend fun enqueueContinuation(countryId: String, delayMillis: Long, tryAtEpochMillis: Long?) =
            OfflineDownloadEnqueueResult.ENQUEUED

        override suspend fun workState(countryId: String) = OfflineDownloadWorkState.MISSING

        override suspend fun cancel(countryId: String) {
            cancelledIds.add(countryId)
        }
    }

    private class StaticPolicy : TileNetworkPolicy {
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

        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, conditionsFlow.value)
    }

    private companion object {
        const val BUILD = "20261117"
        const val NEWER_BUILD = "20261201"
        const val INDEX = "index.json"
        const val PENDING = "pending.json"
        const val AT_X = 8_770
        const val DE_X = 8_700
        const val TILE_Y = 5_710
        val AT_TILE = TileAddress(14, AT_X, TILE_Y)
        val DE_TILE = TileAddress(14, DE_X, TILE_Y)
    }
}
