package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.OfflineCountriesLaunchScenarios
import app.openhikes.core.common.offline.OfflineCountryDigest
import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.common.offline.OfflineStoreList
import app.openhikes.core.data.OfflineCountryArchives
import app.openhikes.core.data.OfflineCountryRepository
import app.openhikes.core.data.OfflineTileArchiveSource
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.OfflineHoldingsState
import app.openhikes.core.model.PendingCountryDownload
import app.openhikes.core.model.TileAddress
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.testing.pmtiles.PMTilesWriter
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class OfflineMapsLocalRecoveryJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Inject
    lateinit var offlineCountryRepository: OfflineCountryRepository

    @Inject
    lateinit var offlineCountryStore: OfflineCountryStore

    @Inject
    lateinit var offlineTileArchiveSource: OfflineTileArchiveSource

    private lateinit var validIndexJson: String
    private lateinit var validPendingJson: String

    @Before
    fun setUp() {
        hiltRule.inject()
        seedInstalledAndPendingOnDisk()
    }

    @After
    fun tearDown() {
        (offlineTileArchiveSource as? OfflineCountryArchives)?.close()
        offlineCountryStore.directory.deleteRecursively()
    }

    @Test
    fun compactSheetExplainsUnreadableIndexPreservesPendingAndRecoversOfflineTileOnTryAgain() {
        offlineCountryStore.indexFile.writeText("{corrupt-index")

        ActivityScenario.launch<MainActivity>(noSignalIntent()).use { _ ->
            openOfflineMapsFromHomeChip()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.OFFLINE_MAPS_HOLDINGS_ERROR),
                timeoutMillis = WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_UNAVAILABLE).assertDoesNotExist()
            composeRule.onNodeWithText("Couldn’t Open Local Download List").assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_TRY_AGAIN)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            assertThat(offlineTileArchiveSource.readBasemapTile(DE_TILE_ADDRESS)).isNull()

            // Retrying while still unreadable preserves pending work and all archives.
            retryWhileUnreadable()
            assertThat(offlineCountryStore.pendingFile.readText()).isEqualTo(validPendingJson)
            assertThat(offlineCountryStore.stagedFileFor(austriaPendingFile()).isFile).isTrue()

            // Restore the original index offline and tap Try Again in the same process.
            offlineCountryStore.indexFile.writeText(validIndexJson)
            recoverAndVerifyInstalledCountriesAndTiles()
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            composeRule.waitUntilMainLooperShows(WAIT_MILLIS) {
                val outlines = renderer.lastOverlayState.value?.countryOutlines.orEmpty()
                outlines.any { it.countryId == "DE" && it.isInstalled } &&
                    outlines.any { it.countryId == "AT" && it.isInstalled }
            }
        }
    }

    @Test
    @Config(qualifiers = "w800dp-h400dp-land")
    fun sidePanelExplainsUnreadablePendingListAndRecoversOfflineTileOnTryAgain() {
        offlineCountryStore.pendingFile.writeText("{corrupt-pending")

        ActivityScenario.launch<MainActivity>(noSignalIntent()).use { _ ->
            openOfflineMapsFromHomeChip()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.OFFLINE_MAPS_HOLDINGS_ERROR),
                timeoutMillis = WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SIDE_PANEL).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_UNAVAILABLE).assertDoesNotExist()
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_TRY_AGAIN)
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            retryWhileUnreadable()
            assertThat(offlineCountryStore.indexFile.readText()).isEqualTo(validIndexJson)
            assertThat(offlineCountryStore.stagedFileFor(austriaPendingFile()).isFile).isTrue()
            assertThat(offlineTileArchiveSource.readBasemapTile(DE_TILE_ADDRESS)).isNull()

            offlineCountryStore.pendingFile.writeText(validPendingJson)
            recoverAndVerifyInstalledCountriesAndTiles()
        }
    }

    private fun retryWhileUnreadable() {
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_TRY_AGAIN).performClick()
        composeRule.waitUntilMainLooperShows(WAIT_MILLIS) {
            offlineCountryRepository.state.value.holdings == OfflineHoldingsState.UNREADABLE
        }
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.OFFLINE_MAPS_TRY_AGAIN) and isEnabled(),
            timeoutMillis = WAIT_MILLIS
        )
    }

    private fun recoverAndVerifyInstalledCountriesAndTiles() {
        // The retry before this one can still be reading: the button shows enabled until the list
        // built on the default dispatcher says otherwise. A disabled Try Again cannot be tapped.
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.OFFLINE_MAPS_TRY_AGAIN) and isEnabled(),
            timeoutMillis = WAIT_MILLIS
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_TRY_AGAIN).performClick()
        composeRule.waitUntilDoesNotExist(
            hasTestTag(OpenHikesTestTags.OFFLINE_MAPS_HOLDINGS_ERROR),
            timeoutMillis = WAIT_MILLIS
        )
        composeRule.waitUntilMainLooperShows(WAIT_MILLIS) {
            offlineCountryRepository.state.value.installed.keys.containsAll(setOf("DE", "AT"))
        }
        // With no signal, the catalog refresh that follows the lists fails last, so once its notice
        // offers Try Again the list is in its final order: Austria has moved from Unfinished to
        // Downloaded, above Germany. A scroll to a row is turned into a list position when asked and
        // carried out a frame later; asked earlier, it can land on Austria, and the one row of room
        // the notice leaves would then hide Germany.
        // The list error is gone by now, so this Try Again is the notice's: enabled, it is no
        // longer refreshing.
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.OFFLINE_MAPS_REFRESH_FAILURE),
            timeoutMillis = WAIT_MILLIS
        )
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.OFFLINE_MAPS_TRY_AGAIN) and isEnabled(),
            timeoutMillis = WAIT_MILLIS
        )
        composeRule.waitUntilAtLeastOneExists(
            hasTestTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN),
            timeoutMillis = WAIT_MILLIS
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("downloaded-DE")
        composeRule.waitUntilAtLeastOneExists(hasText("Germany"), timeoutMillis = WAIT_MILLIS)
        // The pending list is written after the installed state is published: wait for the file.
        composeRule.waitUntilMainLooperShows(WAIT_MILLIS) {
            (offlineCountryStore.readPending() as? OfflineStoreList.Holding)?.items?.isEmpty() == true
        }
        assertThat(offlineTileArchiveSource.readBasemapTile(DE_TILE_ADDRESS)).isEqualTo(DE_TILE_PAYLOAD)
        assertThat(offlineTileArchiveSource.readBasemapTile(AT_TILE_ADDRESS)).isEqualTo(AT_TILE_PAYLOAD)
    }

    private fun openOfflineMapsFromHomeChip() {
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.HOME_OFFLINE_MAPS_CHIP),
            timeoutMillis = WAIT_MILLIS
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.HOME_OFFLINE_MAPS_CHIP).performScrollTo().performClick()
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.OFFLINE_MAPS_BACK),
            timeoutMillis = WAIT_MILLIS
        )
    }

    private fun seedInstalledAndPendingOnDisk() {
        offlineCountryStore.prepare()
        val deBytes = PMTilesWriter.buildArchive(
            listOf(PMTilesWriter.TileSpec(DE_TILE_ADDRESS.z, DE_TILE_ADDRESS.x, DE_TILE_ADDRESS.y, DE_TILE_PAYLOAD))
        )
        val atBytes = PMTilesWriter.buildArchive(
            listOf(PMTilesWriter.TileSpec(AT_TILE_ADDRESS.z, AT_TILE_ADDRESS.x, AT_TILE_ADDRESS.y, AT_TILE_PAYLOAD))
        )
        val germany = OfflineCountry(
            id = "DE",
            build = BUILD,
            schema = 4,
            bounds = OfflineBounds(west = 5.8, south = 47.2, east = 15.1, north = 55.1),
            files = listOf(basemapFile("DE", deBytes))
        )
        val austria = OfflineCountry(
            id = "AT",
            build = BUILD,
            schema = 4,
            bounds = OfflineBounds(west = 9.5, south = 46.4, east = 17.2, north = 49.0),
            files = listOf(basemapFile("AT", atBytes))
        )
        offlineCountryStore.fileFor(germany.files.single()).writeBytes(deBytes)
        offlineCountryStore.stagedFileFor(austria.files.single()).writeBytes(atBytes)
        offlineCountryStore.writeInstalled(listOf(InstalledCountryRecord(germany, installedAtEpochMillis = 1_000L)))
        offlineCountryStore.writePending(listOf(PendingCountryDownload(austria, listOf(OfflineFileRole.BASEMAP))))
        validIndexJson = offlineCountryStore.indexFile.readText()
        validPendingJson = offlineCountryStore.pendingFile.readText()
    }

    private fun austriaPendingFile(): OfflineCountryFile = (
        (offlineCountryStore.readPending() as? OfflineStoreList.Holding)?.items?.firstOrNull()
            ?: PendingCountryDownload(
                country = OfflineCountry(
                    id = "AT",
                    build = BUILD,
                    schema = 4,
                    bounds = OfflineBounds(9.5, 46.4, 17.2, 49.0),
                    files = listOf(basemapFile("AT", ByteArray(0)))
                ),
                roles = listOf(OfflineFileRole.BASEMAP)
            )
        ).files.single()

    private fun basemapFile(id: String, bytes: ByteArray): OfflineCountryFile = OfflineCountryFile(
        role = OfflineFileRole.BASEMAP,
        path = "countries/$id-$BUILD.pmtiles",
        byteCount = bytes.size.toLong(),
        sha256 = OfflineCountryDigest.sha256Hex(bytes),
        minimumZoom = 0,
        maximumZoom = 14
    )

    private fun noSignalIntent(): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE_COUNTRIES, OfflineCountriesLaunchScenarios.NO_SIGNAL)
        }
    }

    private companion object {
        const val BUILD = "20261201"
        const val WAIT_MILLIS = 15_000L
        val DE_TILE_ADDRESS = TileAddress(z = 14, x = 8_587, y = 5_548)
        val DE_TILE_PAYLOAD = "germany-z14-mvt".encodeToByteArray()
        val AT_TILE_ADDRESS = TileAddress(z = 14, x = 8_770, y = 5_710)
        val AT_TILE_PAYLOAD = "at-z14".encodeToByteArray()
    }
}
