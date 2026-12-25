package app.openhikes.core.data

import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.common.offline.OfflineStoreList
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineDownloadFailure
import app.openhikes.core.model.OfflineFileRole
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.SyncFailedException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * In which order an update is put on the disk, so that a power loss at any moment leaves a build that
 * is listed and there. That the disk keeps what is synced is the platform's part, which no test here
 * can show.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflineCountryInstallSyncTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private var onSyncFile: (File) -> Unit = {}
    private var onSyncDirectory: (File) -> Unit = {}
    private val device by lazy {
        TappedCountryHarness(
            store = OfflineCountryStore(
                directory = File(tempFolder.root, OfflineCountryStore.DIRECTORY_NAME),
                syncFile = { onSyncFile(it) },
                syncDirectory = { onSyncDirectory(it) }
            ),
            dispatcher = dispatcher
        )
    }

    @After
    fun tearDown() = device.close()

    @Test
    fun anUpdateIsOnTheDiskBeforeItIsListedAndTheEarlierBuildGoesLast() = runTest(dispatcher.scheduler) {
        val steps = mutableListOf<Step>()
        val repository = repositoryWithAnUpdate()
        onSyncFile = { file ->
            assertThat(file.parentFile).isEqualTo(device.store.stagingDirectory)
            assertThat(file.readBytes()).isEqualTo(device.archive)
            steps += step(file)
        }
        onSyncDirectory = { steps += step(it) }

        assertThat(repository.runScheduledDownload("AT")).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)

        assertThat(steps).containsExactly(
            Step("AT-20261201.pmtiles", installed = EARLIER_FILES, listedBuild = EARLIER),
            Step("AT-detail-20261201.pmtiles", installed = EARLIER_FILES, listedBuild = EARLIER),
            Step("OfflineCountries", installed = EARLIER_FILES + NEWER_FILES, listedBuild = EARLIER),
            Step("OfflineCountries", installed = EARLIER_FILES + NEWER_FILES, listedBuild = NEWER)
        ).inOrder()
        assertThat(installedFiles()).isEqualTo(NEWER_FILES)
    }

    @Test
    fun anUpdateTheDiskRefusesKeepsTheEarlierBuildAndTryAgainFetchesOnlyWhatWasLost() = runTest(dispatcher.scheduler) {
        val repository = repositoryWithAnUpdate()
        val refused = device.store.stagedFileFor(newerFile(OfflineFileRole.DETAIL))
        onSyncFile = { if (it == refused) throw SyncFailedException("No space left on device") }

        assertThat(repository.runScheduledDownload("AT")).isEqualTo(OfflineDownloadExecutionResult.FAILED)

        assertThat(repository.failureOf("AT")).isEqualTo(OfflineDownloadFailure.SPACE)
        assertThat(repository.state.value.downloads["AT"]?.stagedRoles).containsExactly(OfflineFileRole.BASEMAP)
        assertThat(repository.state.value.installed["AT"]?.country?.build).isEqualTo(EARLIER)
        assertThat(listedBuild()).isEqualTo(EARLIER)
        assertThat(installedFiles()).isEqualTo(EARLIER_FILES)
        assertThat(refused.exists()).isFalse()

        onSyncFile = {}
        val transfersBefore = device.server.transferCount
        repository.retryDownload("AT")
        assertThat(repository.runScheduledDownload("AT")).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
        assertThat(device.server.transferCount).isEqualTo(transfersBefore + 1)
        assertThat(listedBuild()).isEqualTo(NEWER)
        assertThat(installedFiles()).isEqualTo(NEWER_FILES)
    }

    /** Syncing a large map can take seconds. */
    @Test
    fun aTapOnTheListDoesNotWaitForTheSync() = runTest(dispatcher.scheduler) {
        val repository = repositoryWithAnUpdate()
        val answered = mutableListOf<Boolean>()
        onSyncFile = {
            val tap = CoroutineScope(UnconfinedTestDispatcher(testScheduler)).launch {
                repository.setIncludesElevation(answered.isEmpty())
            }
            answered += tap.isCompleted
        }

        assertThat(repository.runScheduledDownload("AT")).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)

        assertThat(answered).containsExactly(true, true)
    }

    /** [EARLIER] is installed, and [NEWER] was tapped and is about to be fetched. */
    private suspend fun repositoryWithAnUpdate(): DefaultOfflineCountryRepository {
        device.installOnDisk(device.country("AT", OfflineFileRole.BASEMAP, build = EARLIER))
        device.server.countries =
            listOf(device.country("AT", OfflineFileRole.BASEMAP, OfflineFileRole.DETAIL, build = NEWER))
        device.server.payload = device.archive
        return device.newRepository().also { repository ->
            repository.start()
            repository.refreshCatalog()
            repository.downloadCountry("AT")
        }
    }

    private fun newerFile(role: OfflineFileRole): OfflineCountryFile =
        device.server.countries.single().files.single { it.role == role }

    private fun step(synced: File) = Step(synced.name, installedFiles(), listedBuild())

    private fun installedFiles(): Set<String> =
        device.store.directory.list().orEmpty().filter { it.endsWith(OfflineCountryFile.FILE_EXTENSION) }.toSet()

    private fun listedBuild(): String =
        (device.store.readIndex() as OfflineStoreList.Holding).items.single().country.build

    /** One sync, with what was in place and listed by then. */
    private data class Step(val synced: String, val installed: Set<String>, val listedBuild: String)

    private companion object {
        const val EARLIER = "20261117"
        const val NEWER = "20261201"
        val EARLIER_FILES = setOf("AT-$EARLIER.pmtiles")
        val NEWER_FILES = setOf("AT-$NEWER.pmtiles", "AT-detail-$NEWER.pmtiles")
    }
}
