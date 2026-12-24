package app.openhikes.core.data

import androidx.datastore.core.DataStoreFactory
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.offline.OfflineCountryDigest
import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.common.pmtiles.PMTilesWriter
import app.openhikes.core.datastore.OpenHikesPreferencesDataSource
import app.openhikes.core.datastore.UserPreferencesSerializer
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineCountryManifest
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.ThermalSeverity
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
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * *Extra Detail* and *Elevation Data* against a real settings store that can refuse a write: the
 * switch, the sizes shown and the next download follow only what the store really holds.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflineCountryOptionSaveTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val basemapBytes = archive(z = 14, payload = "si-z14")
    private val detailBytes = archive(z = 15, payload = "si-z15-buildings-and-benches")
    private val elevationBytes = archive(z = 12, payload = "si-heights-heights-heights-heights")
    private val slovenia = buildCountry()
    private val fullSize = (basemapBytes.size + detailBytes.size + elevationBytes.size).toLong()

    @Test
    fun refusedExtraDetailWriteKeepsSizesAndNextDownloadOnTheSavedValueUntilATryAgainSaves() = runTest {
        val harness = createHarness()
        val repo = harness.newRepository()
        repo.refreshCatalog()

        harness.settings.refuseWrites = true
        assertThat(repo.setIncludesDetail(false)).isFalse()
        assertThat(repo.state.value.includesDetail).isTrue()
        assertThat(repo.state.value.byteCount(slovenia)).isEqualTo(fullSize)
        assertThat(repo.state.value.listedByteCount(slovenia)).isEqualTo(fullSize)

        // Reopening with the same store: still the saved value, and the download brings detail.
        val reopened = harness.newRepository()
        reopened.refreshCatalog()
        assertThat(reopened.state.value.includesDetail).isTrue()
        reopened.downloadCountry("SI")
        assertThat(reopened.state.value.downloads["SI"]?.roles)
            .containsExactly(OfflineFileRole.BASEMAP, OfflineFileRole.DETAIL, OfflineFileRole.ELEVATION)
        reopened.cancelDownload("SI")

        // Try Again once the store accepts writes.
        harness.settings.refuseWrites = false
        assertThat(reopened.setIncludesDetail(false)).isTrue()
        assertThat(reopened.state.value.includesDetail).isFalse()
        assertThat(reopened.state.value.byteCount(slovenia)).isEqualTo(fullSize - detailBytes.size)

        val restarted = harness.newRepository()
        restarted.refreshCatalog()
        assertThat(restarted.state.value.includesDetail).isFalse()
        assertThat(restarted.state.value.includesElevation).isTrue()
        assertThat(restarted.state.value.byteCount(slovenia)).isEqualTo(fullSize - detailBytes.size)
        restarted.downloadCountry("SI")
        assertThat(restarted.state.value.downloads["SI"]?.roles)
            .containsExactly(OfflineFileRole.BASEMAP, OfflineFileRole.ELEVATION)
    }

    @Test
    fun refusedElevationDataWriteKeepsSizesAndNextDownloadOnTheSavedValueUntilATryAgainSaves() = runTest {
        val harness = createHarness()
        val repo = harness.newRepository()
        repo.refreshCatalog()

        harness.settings.refuseWrites = true
        assertThat(repo.setIncludesElevation(false)).isFalse()
        assertThat(repo.state.value.includesElevation).isTrue()
        assertThat(repo.state.value.byteCount(slovenia)).isEqualTo(fullSize)

        val reopened = harness.newRepository()
        reopened.refreshCatalog()
        assertThat(reopened.state.value.includesElevation).isTrue()
        reopened.downloadCountry("SI")
        assertThat(reopened.state.value.downloads["SI"]?.roles)
            .containsExactly(OfflineFileRole.BASEMAP, OfflineFileRole.DETAIL, OfflineFileRole.ELEVATION)
        reopened.cancelDownload("SI")

        harness.settings.refuseWrites = false
        assertThat(reopened.setIncludesElevation(false)).isTrue()
        assertThat(reopened.state.value.byteCount(slovenia)).isEqualTo(fullSize - elevationBytes.size)

        val restarted = harness.newRepository()
        restarted.refreshCatalog()
        assertThat(restarted.state.value.includesElevation).isFalse()
        assertThat(restarted.state.value.includesDetail).isTrue()
        restarted.downloadCountry("SI")
        assertThat(restarted.state.value.downloads["SI"]?.roles)
            .containsExactly(OfflineFileRole.BASEMAP, OfflineFileRole.DETAIL)
    }

    @Test
    fun refusedTurnOffOffersNoRemovalOfFilesAlreadyDownloaded() = runTest {
        val harness = createHarness()
        val repo = harness.newRepository()
        repo.refreshCatalog()
        repo.downloadCountry("SI")
        assertThat(repo.runScheduledDownload("SI")).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
        assertThat(repo.state.value.installed["SI"]?.hasDetail).isTrue()

        harness.settings.refuseWrites = true
        assertThat(repo.setIncludesDetail(false)).isFalse()
        assertThat(repo.setIncludesElevation(false)).isFalse()
        assertThat(repo.state.value.removal("SI")).isNull()
        assertThat(repo.state.value.installed["SI"]?.hasDetail).isTrue()
        assertThat(repo.state.value.installed["SI"]?.hasElevation).isTrue()
    }

    @Test
    fun downloadStartedWhileAWriteIsUnderWayUsesTheValueThatGetsSaved() = runTest {
        val harness = createHarness()
        val repo = harness.newRepository()
        repo.refreshCatalog()

        val gate = CompletableDeferred<Unit>()
        harness.settings.gate = gate
        val write = async { repo.setIncludesDetail(false) }
        runCurrent()
        val download = async { repo.downloadCountry("SI") }
        runCurrent()
        val plannedDuringWrite = repo.state.value.downloads
        gate.complete(Unit)
        assertThat(plannedDuringWrite).isEmpty()
        assertThat(write.await()).isTrue()
        download.await()

        assertThat(repo.state.value.downloads["SI"]?.roles)
            .containsExactly(OfflineFileRole.BASEMAP, OfflineFileRole.ELEVATION)
    }

    @Test
    fun downloadStartedWhileARefusedWriteIsUnderWayKeepsTheSavedValue() = runTest {
        val harness = createHarness()
        val repo = harness.newRepository()
        repo.refreshCatalog()

        val gate = CompletableDeferred<Unit>()
        harness.settings.gate = gate
        harness.settings.refuseWrites = true
        val write = async { repo.setIncludesElevation(false) }
        runCurrent()
        val download = async { repo.downloadCountry("SI") }
        runCurrent()
        gate.complete(Unit)
        assertThat(write.await()).isFalse()
        download.await()

        assertThat(repo.state.value.includesElevation).isTrue()
        assertThat(repo.state.value.downloads["SI"]?.roles)
            .containsExactly(OfflineFileRole.BASEMAP, OfflineFileRole.DETAIL, OfflineFileRole.ELEVATION)
    }

    @Test
    fun twoQuickWritesLandInTheOrderAskedSoTheStateMatchesTheStore() = runTest {
        val harness = createHarness()
        val repo = harness.newRepository()
        repo.refreshCatalog()

        val gate = CompletableDeferred<Unit>()
        harness.settings.gate = gate
        val turnOff = async { repo.setIncludesDetail(false) }
        runCurrent()
        harness.settings.gate = null
        val turnBackOn = async { repo.setIncludesDetail(true) }
        runCurrent()
        gate.complete(Unit)
        assertThat(turnOff.await()).isTrue()
        assertThat(turnBackOn.await()).isTrue()

        assertThat(repo.state.value.includesDetail).isTrue()
        val restarted = harness.newRepository()
        restarted.start()
        assertThat(restarted.state.value.includesDetail).isTrue()
    }

    private fun TestScope.createHarness(): Harness {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dataStore = DataStoreFactory.create(
            serializer = UserPreferencesSerializer,
            scope = CoroutineScope(backgroundScope.coroutineContext + dispatcher),
            produceFile = { File(tempFolder.root, "user_prefs.pb") }
        )
        val settings = RefusingSettingsRepository(
            OfflineFirstUserSettingsRepository(
                preferencesDataSource = OpenHikesPreferencesDataSource(dataStore),
                ioDispatcher = dispatcher,
                regionalUnits = RegionalUnitsSource(flowOf(RegionalUnits())),
                darkModeAtLaunch = DarkModeAtLaunch { false },
                clock = TestClock()
            )
        )
        return Harness(
            store = OfflineCountryStore(File(tempFolder.root, "OfflineCountries")),
            server = StubServer(
                manifest = OfflineCountryManifest(version = 1, countries = listOf(slovenia)),
                payloads = mapOf(
                    "SI-20261117.pmtiles" to basemapBytes,
                    "SI-detail-20261117.pmtiles" to detailBytes,
                    "SI-elevation-20261117.pmtiles" to elevationBytes
                )
            ),
            settings = settings,
            dispatcher = dispatcher
        )
    }

    private fun archive(z: Int, payload: String): ByteArray = PMTilesWriter.buildArchive(
        tiles = listOf(PMTilesWriter.TileSpec(z = z, x = 8, y = 5, payload = payload.encodeToByteArray()))
    )

    private fun buildCountry(): OfflineCountry = OfflineCountry(
        id = "SI",
        build = "20261117",
        schema = 4,
        bounds = OfflineBounds(13.6, 45.45, 16.6, 46.85),
        files = listOf(
            countryFile(OfflineFileRole.BASEMAP, "countries/SI-20261117.pmtiles", basemapBytes, 0, 14),
            countryFile(OfflineFileRole.DETAIL, "countries/SI-detail-20261117.pmtiles", detailBytes, 15, 15),
            countryFile(OfflineFileRole.ELEVATION, "countries/SI-elevation-20261117.pmtiles", elevationBytes, 12, 12)
        )
    )

    private fun countryFile(
        role: OfflineFileRole,
        path: String,
        bytes: ByteArray,
        minZoom: Int,
        maxZoom: Int
    ): OfflineCountryFile = OfflineCountryFile(
        role = role,
        path = path,
        byteCount = bytes.size.toLong(),
        sha256 = OfflineCountryDigest.sha256Hex(bytes),
        minimumZoom = minZoom,
        maximumZoom = maxZoom
    )

    private class Harness(
        val store: OfflineCountryStore,
        val server: StubServer,
        val settings: RefusingSettingsRepository,
        val dispatcher: CoroutineDispatcher
    ) {
        private val archives = OfflineCountryArchives()
        private val policy = StaticPolicy()

        fun newRepository(): DefaultOfflineCountryRepository = DefaultOfflineCountryRepository(
            store = store,
            server = server,
            scheduler = NoOpScheduler(),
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
    }

    /** The real settings store, except that it can hold a write back or refuse it as a full disk would. */
    private class RefusingSettingsRepository(private val real: UserSettingsRepository) :
        UserSettingsRepository by real {
        var refuseWrites: Boolean = false
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun setOfflineCountriesExtraDetail(enabled: Boolean) {
            awaitAndMaybeRefuse()
            real.setOfflineCountriesExtraDetail(enabled)
        }

        override suspend fun setOfflineCountriesElevationData(enabled: Boolean) {
            awaitAndMaybeRefuse()
            real.setOfflineCountriesElevationData(enabled)
        }

        private suspend fun awaitAndMaybeRefuse() {
            gate?.await()
            if (refuseWrites) throw IOException("No space left on device")
        }
    }

    private class StubServer(
        private val manifest: OfflineCountryManifest,
        private val payloads: Map<String, ByteArray>
    ) : OfflineCountryServer {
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
            destinationFile.parentFile?.mkdirs()
            destinationFile.writeBytes(bytes)
            onProgress(bytes.size.toLong())
            return OfflineFileTransferStatus.COMPLETE
        }
    }

    private class NoOpScheduler : OfflineCountryDownloadScheduler {
        override suspend fun enqueue(countryId: String) = OfflineDownloadEnqueueResult.ENQUEUED

        override suspend fun enqueueContinuation(countryId: String, delayMillis: Long, tryAtEpochMillis: Long?) =
            OfflineDownloadEnqueueResult.ENQUEUED

        override suspend fun workState(countryId: String) = OfflineDownloadWorkState.MISSING

        override suspend fun cancel(countryId: String) = Unit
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
}
