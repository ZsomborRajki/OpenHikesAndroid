package app.openhikes.core.data

import app.openhikes.core.common.offline.OfflineCountryDigest
import app.openhikes.core.common.pmtiles.PMTilesHeader
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineDownloadFailure
import app.openhikes.core.model.OfflineDownloadPhase
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.PendingCountryDownload
import app.openhikes.core.model.TileNetworkConditions
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * What becomes of a download the hiker taps when they leave the screen at once, the server's list
 * cannot be read, or the process ends.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflineCountryTappedDownloadTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    /** Not the tests' own, so the repository's work leaves the caller's dispatcher as it does in the app. */
    private val dispatcher = StandardTestDispatcher()
    private val device by lazy { TappedCountryHarness(File(tempFolder.root, "OfflineCountries"), dispatcher) }

    @After
    fun tearDown() = device.close()

    private val rebuilt by lazy {
        device.archive.copyOf().also { bytes ->
            PMTilesHeader.parse(bytes).copy(centerZoom = 4).toByteArray().copyInto(bytes)
        }
    }

    private fun OfflineCountry.rebuild(vararg roles: OfflineFileRole) = copy(
        files = files.map { if (it.role in roles) it.copy(sha256 = OfflineCountryDigest.sha256Hex(rebuilt)) else it }
    )

    @Test
    fun retryVerifiesTheSameDaysRebuiltArchiveAgainstTheCorrectedDigest() = runTest(dispatcher.scheduler) {
        val repository = device.newRepository()
        device.server.payload = rebuilt
        repository.failAsDamaged("DE")

        val corrected = device.server.countries.last().rebuild(OfflineFileRole.BASEMAP)
        device.server.countries = listOf(corrected)
        repository.retryDownload("DE")

        assertThat(device.pendingOnDisk().single().country).isEqualTo(corrected)
        assertThat(repository.runScheduledDownloadStep("DE").result).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
        assertThat(repository.state.value.installed.getValue("DE").country).isEqualTo(corrected)
    }

    @Test
    fun retryKeepsOnlyTheUnchangedStagedAndPartialArchives() = runTest(dispatcher.scheduler) {
        val country = device.country(
            "AT",
            OfflineFileRole.BASEMAP,
            OfflineFileRole.DETAIL,
            OfflineFileRole.TRAILS,
            OfflineFileRole.PLACES
        )
        val files = country.files.associateBy { it.role }
        val base = files.getValue(OfflineFileRole.BASEMAP)
        val detail = files.getValue(OfflineFileRole.DETAIL)
        val trails = files.getValue(OfflineFileRole.TRAILS)
        val places = files.getValue(OfflineFileRole.PLACES)
        val store = device.store
        store.prepare()
        val roles = country.files.map { it.role }
        store.writePending(listOf(PendingCountryDownload(country, roles, failure = OfflineDownloadFailure.SPACE)))
        store.stagedFileFor(base).writeBytes(device.archive)
        store.stagedFileFor(detail).writeBytes(device.archive)
        store.partialFileFor(trails).writeBytes(device.archive.copyOf(40))
        store.partialFileFor(places).writeBytes(device.archive.copyOf(30))
        device.server.countries = listOf(country.rebuild(detail.role, places.role))
        val repository = device.newRepository()
        repository.start()
        repository.retryDownload("AT")

        val retry = repository.state.value.downloads.getValue("AT")
        assertThat(retry.roles).containsExactlyElementsIn(roles)
        assertThat(retry.stagedRoles).containsExactly(base.role)
        assertThat(retry.writtenBytes).isEqualTo(base.byteCount + 40)
        assertThat(store.stagedFileFor(base).readBytes()).isEqualTo(device.archive)
        assertThat(store.partialFileFor(trails).length()).isEqualTo(40L)
        assertThat(store.stagedFileFor(detail).exists()).isFalse()
        assertThat(store.partialFileFor(places).exists()).isFalse()
    }

    @Test
    fun retryDiscardsRebuiltDetailAfterAnotherDownloadSavedTheSmallerSelection() = runTest(dispatcher.scheduler) {
        val country = device.country("AT", OfflineFileRole.BASEMAP, OfflineFileRole.DETAIL, OfflineFileRole.TRAILS)
        val (base, detail, trails) = country.files
        val store = device.store
        store.prepare()
        val roles = country.files.map { it.role }
        store.writePending(listOf(PendingCountryDownload(country, roles, failure = OfflineDownloadFailure.SPACE)))
        store.stagedFileFor(base).writeBytes(device.archive)
        store.stagedFileFor(detail).writeBytes(device.archive)
        val corrected = country.rebuild(detail.role, trails.role)
        device.server.countries = listOf(corrected, device.server.countries.last())
        val repository = device.newRepository()
        repository.start()
        repository.refreshCatalog()
        repository.downloadCountry("DE")

        repository.setIncludesDetail(false)
        device.policy.setConditions(TappedCountryHarness.ON_WIFI.copy(isPowerSaveMode = true))
        repository.retryDownload("AT")
        assertThat(repository.failureOf("AT")).isEqualTo(OfflineDownloadFailure.CONSERVING)
        repository.cancelDownload("DE")
        val smaller = device.pendingOnDisk().single()
        assertThat(smaller.roles).containsExactly(base.role, trails.role)
        assertThat(smaller.country).isEqualTo(corrected)
        assertThat(store.stagedFileFor(detail).isFile).isTrue()

        repository.setIncludesDetail(true)
        device.policy.setConditions(TappedCountryHarness.ON_WIFI)
        device.server.payload = rebuilt
        repository.retryDownload("AT")
        assertThat(repository.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
        assertThat(device.server.transferCount).isEqualTo(2)
        assertThat(repository.state.value.installed.getValue("AT").country).isEqualTo(corrected)
        assertThat(store.fileFor(detail).readBytes()).isEqualTo(rebuilt)
    }

    @Test
    fun cancelClearsDroppedArchivesAfterAnotherDownloadSavedTheSmallerSelection() = runTest(dispatcher.scheduler) {
        val country = device.country(
            "AT",
            OfflineFileRole.BASEMAP,
            OfflineFileRole.DETAIL,
            OfflineFileRole.DETAIL_EXTRAS
        )
        val (base, detail, extras) = country.files
        val other = device.server.countries.last()
        val store = device.store
        val old = device.country("AT", OfflineFileRole.BASEMAP, build = "20261116")
        device.installOnDisk(old)
        val roles = country.files.map { it.role }
        store.writePending(listOf(PendingCountryDownload(country, roles, failure = OfflineDownloadFailure.SPACE)))
        val staged = store.stagedFileFor(detail).apply { writeBytes(device.archive) }
        val partial = store.partialFileFor(extras).apply { writeBytes(device.archive.copyOf(40)) }
        val corrected = country.rebuild(base.role, detail.role, extras.role)
        device.server.countries = listOf(corrected.copy(files = corrected.files.dropLast(1)), other)
        val repository = device.newRepository()
        repository.start()
        repository.setIncludesDetail(false)
        device.policy.setConditions(TappedCountryHarness.ON_WIFI.copy(isPowerSaveMode = true))
        repository.retryDownload("AT")
        assertThat(repository.failureOf("AT")).isEqualTo(OfflineDownloadFailure.CONSERVING)
        device.policy.setConditions(TappedCountryHarness.ON_WIFI)
        repository.downloadCountry("DE")
        val sibling = store.partialFileFor(other.files.single()).apply { writeBytes(device.archive.copyOf(30)) }
        assertThat(device.pendingOnDisk().first { it.country.id == "AT" }.roles).containsExactly(base.role)

        assertThat(repository.cancelDownload("AT")).isEqualTo(OfflineRemovalOutcome.Removed)
        assertThat(staged.exists()).isFalse()
        assertThat(partial.exists()).isFalse()
        assertThat(store.fileFor(old.files.single()).readBytes()).isEqualTo(device.archive)
        assertThat(sibling.length()).isEqualTo(30L)
        assertThat(device.pendingOnDisk().single().country).isEqualTo(other)

        device.server.countries = listOf(corrected, other)
        device.server.payload = rebuilt
        repository.setIncludesDetail(true)
        repository.refreshCatalog()
        repository.downloadCountry("AT")
        assertThat(repository.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
        assertThat(store.fileFor(detail).readBytes()).isEqualTo(rebuilt)
        assertThat(store.fileFor(extras).readBytes()).isEqualTo(rebuilt)
    }

    @Test
    fun retryCannotClaimUntrackedPartialUntilItIsCleared() = runTest(dispatcher.scheduler) {
        val country = device.server.countries.first()
        val (base, detail) = country.files
        val store = device.store
        store.prepare()
        val pending = PendingCountryDownload(country, listOf(base.role), failure = OfflineDownloadFailure.SPACE)
        store.writePending(listOf(pending))
        val repository = device.newRepository()
        repository.start()
        val partial = store.partialFileFor(detail)
        partial.mkdirs()
        File(partial, "blocker").createNewFile()

        repository.retryDownload("AT")
        assertThat(repository.failureOf("AT")).isEqualTo(OfflineDownloadFailure.SPACE)
        assertThat(device.pendingOnDisk().single().roles).containsExactly(base.role)
        assertThat(device.scheduler.enqueuedIds).isEmpty()

        assertThat(partial.deleteRecursively()).isTrue()
        partial.writeBytes(rebuilt.copyOf(40))
        repository.retryDownload("AT")
        assertThat(partial.exists()).isFalse()
        assertThat(device.pendingOnDisk().single().roles).containsExactly(base.role, detail.role)
        assertThat(device.scheduler.enqueuedIds).containsExactly("AT")
    }

    @Test
    fun retryingExtraDetailKeepsTheInstalledMapAndItsOriginalDigest() = runTest(dispatcher.scheduler) {
        val installed = device.country("AT", OfflineFileRole.BASEMAP)
        device.installOnDisk(installed)
        val repository = device.newRepository()
        repository.refreshCatalog()
        device.server.payload = rebuilt
        repository.extendCountry("AT")
        assertThat(repository.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.FAILED)

        val corrected = device.server.countries.first().rebuild(OfflineFileRole.BASEMAP, OfflineFileRole.DETAIL)
        device.server.countries = listOf(corrected)
        repository.retryDownload("AT")

        assertThat(device.pendingOnDisk().single().roles).containsExactly(OfflineFileRole.DETAIL)
        assertThat(repository.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
        val held = repository.state.value.installed.getValue("AT")
        assertThat(held.files).containsExactly(installed.files.single(), corrected.files.last())
        assertThat(device.store.fileFor(installed.files.single()).readBytes()).isEqualTo(device.archive)
    }

    @Test
    fun retryIsShownAtOnceAndQueuedOnceThoughTheHikerLeavesWhileTheListIsRead() = runTest(dispatcher.scheduler) {
        val repository = device.newRepository()
        repository.failAsDamaged("AT")
        val fetchesBefore = device.server.manifestFetchCount
        val listGate = device.server.holdBackTheList()

        val offlineMaps = launch { repository.retryDownload("AT") }
        runCurrent()
        assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.STARTING)
        // A tap on the hike's page has nothing to try again, and does not wait for the first.
        val hikePage = launch { repository.retryDownload("AT") }
        runCurrent()
        assertThat(hikePage.isCompleted).isTrue()

        offlineMaps.cancelAndJoin()
        runCurrent()
        assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.STARTING)
        // The failed attempt's request, run again meanwhile, transfers nothing.
        val transfersBefore = device.server.transferCount
        assertThat(repository.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.FAILED)
        assertThat(device.server.transferCount).isEqualTo(transfersBefore)
        assertThat(device.scheduler.enqueuedIds).containsExactly("AT")

        listGate.complete(Unit)
        advanceUntilIdle()
        assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.DOWNLOADING)
        assertThat(device.scheduler.enqueuedIds).containsExactly("AT", "AT")
        assertThat(device.server.manifestFetchCount).isEqualTo(fetchesBefore + 1)
    }

    @Test
    fun retryWithAnUnreadableListFailsWithItsReason() = runTest(dispatcher.scheduler) {
        val repository = device.newRepository()
        repository.failAsDamaged("AT")

        for (error in listOf(IOException("Weak signal"), SerializationException("Truncated JSON"))) {
            device.server.nextManifestError = error
            repository.retryDownload("AT")
            assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.FAILED)
            assertThat(repository.failureOf("AT")).isEqualTo(OfflineDownloadFailure.CONNECTION)
            assertThat(device.pendingOnDisk().single().failure).isEqualTo(OfflineDownloadFailure.CONNECTION)
        }
        assertThat(device.scheduler.enqueuedIds).containsExactly("AT")
    }

    @Test
    fun retryWithAnUnreadableListGoesOnOnlyWhereTheDeviceSavesDataOrPower() = runTest(dispatcher.scheduler) {
        val repository = device.newRepository()
        repository.failAsDamaged("AT")
        suspend fun retryUnread(conditions: TileNetworkConditions) {
            device.policy.setConditions(conditions)
            device.server.nextManifestError = IOException("No answer")
            repository.retryDownload("AT")
        }

        // No signal, or a weak one: *Couldn’t download. Try again on Wi-Fi.*
        for (conditions in listOf(
            TileNetworkConditions(isOnline = false),
            TappedCountryHarness.ON_WIFI.copy(isMetered = true)
        )) {
            retryUnread(conditions)
            assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.FAILED)
            assertThat(repository.failureOf("AT")).isEqualTo(OfflineDownloadFailure.CONNECTION)
        }
        retryUnread(TappedCountryHarness.ON_WIFI.copy(isPowerSaveMode = true))
        assertThat(repository.failureOf("AT")).isEqualTo(OfflineDownloadFailure.CONSERVING)
        assertThat(device.scheduler.enqueuedIds).containsExactly("AT")

        retryUnread(TappedCountryHarness.ON_WIFI.copy(isMetered = true, isDataSaverEnabled = true))
        assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.WAITING_FOR_WIFI)
        assertThat(device.scheduler.enqueuedIds).containsExactly("AT", "AT")
    }

    @Test
    fun retryLostWithTheProcessWhileTheListIsReadShowsItsFailureAgain() = runTest(dispatcher.scheduler) {
        val repository = device.newRepository()
        repository.failAsDamaged("AT")
        device.server.holdBackTheList()
        val retry = launch { repository.retryDownload("AT") }
        runCurrent()
        // Another country's download writes the list of downloads meanwhile.
        repository.downloadCountry("DE")
        assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.STARTING)
        retry.cancel()

        val relaunched = device.newRepository()
        relaunched.start()
        assertThat(relaunched.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.FAILED)
        assertThat(relaunched.failureOf("AT")).isEqualTo(OfflineDownloadFailure.DAMAGED)
        assertThat(relaunched.phaseOf("DE")).isEqualTo(OfflineDownloadPhase.DOWNLOADING)
        assertThat(device.scheduler.enqueuedIds).containsExactly("AT", "DE").inOrder()
    }

    @Test
    fun failureOfATriedAgainDownloadIsStillThereAfterARestart() = runTest(dispatcher.scheduler) {
        var repository = device.newRepository()
        repository.refreshCatalog()
        device.policy.setConditions(TappedCountryHarness.ON_WIFI.copy(isPowerSaveMode = true))
        repository.downloadCountry("AT")
        assertThat(repository.failureOf("AT")).isEqualTo(OfflineDownloadFailure.CONSERVING)

        device.policy.setConditions(TappedCountryHarness.ON_WIFI)
        device.server.nextManifestError = IOException("No answer")
        repository.retryDownload("AT")
        repository = device.newRepository()
        repository.start()
        assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.FAILED)
        assertThat(repository.failureOf("AT")).isEqualTo(OfflineDownloadFailure.CONNECTION)

        // The server has moved on to a newer build, which is refused.
        device.server.countries = listOf(device.country("AT", OfflineFileRole.BASEMAP, build = "20261201"))
        device.policy.setConditions(TappedCountryHarness.ON_WIFI.copy(isPowerSaveMode = true))
        repository.retryDownload("AT")
        repository = device.newRepository()
        repository.start()
        assertThat(repository.failureOf("AT")).isEqualTo(OfflineDownloadFailure.CONSERVING)
        assertThat(repository.state.value.downloads.getValue("AT").country.build).isEqualTo("20261201")
        assertThat(device.scheduler.enqueuedIds).isEmpty()
    }

    @Test
    fun firstDownloadIsQueuedThoughTheHikerLeavesAtOnce() = runTest(dispatcher.scheduler) {
        device.newRepository().refreshCatalog()

        // A cold start still has the lists on disk to read. Undispatched, as a tap on the main thread is.
        val repository = device.newRepository()
        val tap = launch(start = CoroutineStart.UNDISPATCHED) { repository.downloadCountry("AT") }
        tap.cancelAndJoin()
        advanceUntilIdle()
        assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.DOWNLOADING)
        assertThat(device.scheduler.enqueuedIds).containsExactly("AT")
    }

    @Test
    fun downloadThatOnlyHasToBeCheckedIsInstalledThoughTheHikerLeavesAtOnce() = runTest(dispatcher.scheduler) {
        val germany = device.country("DE", OfflineFileRole.BASEMAP)
        device.store.prepare()
        device.store.writePending(listOf(PendingCountryDownload(germany, listOf(OfflineFileRole.BASEMAP))))
        device.store.stagedFileFor(germany.files.single()).writeBytes(device.archive)

        val repository = device.newRepository()
        val screen = launch { repository.start() }
        repository.state.first { it.downloads["DE"]?.phase == OfflineDownloadPhase.CHECKING }
        screen.cancelAndJoin()
        advanceUntilIdle()
        assertThat(repository.state.value.installed.keys).containsExactly("DE")
        assertThat(repository.state.value.downloads).isEmpty()
        assertThat(repository.state.value.recovering).isEmpty()
    }
}
