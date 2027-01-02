package app.openhikes.feature.hikes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryDownload
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineDownloadFailure
import app.openhikes.core.model.OfflineDownloadPhase
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.OfflineRouteSaving
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The hike's Offline Maps choices in short windows at 200% text: every country, retry and cancel
 * stays reachable, and a fully saved route reads as a status rather than a button that does nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w800dp-h400dp-land", fontScale = 2.0f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HikeOfflineCountryDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val countries = listOf("DE", "AT", "IT", "SI").map(::country)
    private val quotedSize = "15.0 MB"

    @Test
    fun landscapePhoneReachesTheLastOfFourCountriesAndDownloadsOnlyIt() {
        assertLastCountryReachable()
    }

    @Test
    @Config(qualifiers = "w411dp-h360dp-port", fontScale = 2.0f)
    fun splitScreenReachesTheLastOfFourCountriesAndDownloadsOnlyIt() {
        assertLastCountryReachable()
    }

    @Test
    fun failedDownloadKeepsTryAgainCancelAndCloseReachable() {
        val retried = mutableListOf<String>()
        val cancelled = mutableListOf<String>()
        var dismissed = 0
        val slovenia = countries.last()
        setDialog(
            coverage = HikeOfflineCoverageState(
                crossed = countries,
                missing = countries.dropLast(1),
                activeDownload = OfflineCountryDownload(
                    country = slovenia,
                    roles = listOf(OfflineFileRole.BASEMAP),
                    phase = OfflineDownloadPhase.FAILED,
                    failure = OfflineDownloadFailure.SPACE
                ),
                showDialog = true
            ),
            onRetry = { retried += it },
            onCancel = { cancelled += it },
            onDismiss = { dismissed++ }
        )

        composeRule.onNodeWithText("Try Again").performScrollTo().assertIsDisplayed()
            .assertHeightIsAtLeast(MIN_TOUCH_TARGET)
        composeRule.onNodeWithText("Cancel Download").performScrollTo().assertIsDisplayed()
            .assertHeightIsAtLeast(MIN_TOUCH_TARGET)
            .performClick()
        assertThat(cancelled).containsExactly("SI")
        assertThat(retried).isEmpty()
        composeRule.onNodeWithText("Close").assertIsDisplayed().assertHeightIsAtLeast(MIN_TOUCH_TARGET)
        assertThat(dismissed).isEqualTo(1)
    }

    @Test
    fun fullySavedRouteReadsAsAStatusWithNoDeadButton() {
        setButton(HikeOfflineCoverageState(crossed = countries, saving = OfflineRouteSaving.WHOLE))

        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_COUNTRY_STATUS)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Offline Maps")))
            .assert(stateDescription("Saved"))
            .assert(!hasClickAction())
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Role))
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_COUNTRY_BUTTON, useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun partlySavedRouteWithNothingLeftToDownloadReadsAsItsOwnStatus() {
        setButton(HikeOfflineCoverageState(crossed = countries, saving = OfflineRouteSaving.PART))

        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_COUNTRY_STATUS)
            .assertIsDisplayed()
            .assert(stateDescription("Partly Saved"))
            .assert(!hasClickAction())
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_COUNTRY_BUTTON).assertDoesNotExist()
    }

    @Test
    fun routeWithCountriesToDownloadKeepsTheButton() {
        var opened = 0
        setButton(
            HikeOfflineCoverageState(crossed = countries, missing = countries.takeLast(1)),
            onClick = { opened++ }
        )

        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_COUNTRY_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(MIN_TOUCH_TARGET)
            .assertTextEquals("Offline")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
            .performClick()
        assertThat(opened).isEqualTo(1)
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_COUNTRY_STATUS).assertDoesNotExist()
    }

    @Test
    fun pausedDownloadDialogShowsRetainedProgressAndExplainsAutomaticResume() {
        val france = country("FR")
        setDialog(
            coverage = HikeOfflineCoverageState(
                crossed = listOf(france),
                activeDownload = OfflineCountryDownload(
                    country = france,
                    roles = listOf(OfflineFileRole.BASEMAP),
                    phase = OfflineDownloadPhase.PAUSED_CONSERVING,
                    writtenBytes = 450L,
                    totalBytes = 1_000L
                )
            )
        )

        composeRule.onNodeWithText(
            "45% · The download is paused until Battery Saver is off and the device is cool, " +
                "then it continues on its own."
        ).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Cancel Download").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun openDialogAnnouncesTheWaitForAnotherTryAndKeepsQuietAboutTheBytes() {
        val france = country("FR")
        var download by mutableStateOf(
            OfflineCountryDownload(
                country = france,
                roles = listOf(OfflineFileRole.BASEMAP),
                phase = OfflineDownloadPhase.DOWNLOADING,
                writtenBytes = 450L,
                totalBytes = 1_000L
            )
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeOfflineCountryDialog(
                    coverage = HikeOfflineCoverageState(crossed = listOf(france), activeDownload = download),
                    onDownloadCountry = {},
                    onRetryCountry = {},
                    onCancelCountry = {},
                    onDismiss = {}
                )
            }
        }
        val quiet = SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion)
        composeRule.onNodeWithText("45%", substring = true).assert(quiet)

        composeRule.runOnIdle { download = download.copy(phase = OfflineDownloadPhase.RETRYING) }
        composeRule.onNodeWithText("45% · Trying again automatically")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule.runOnIdle {
            download = download.copy(phase = OfflineDownloadPhase.DOWNLOADING, writtenBytes = 700L)
        }
        composeRule.onNodeWithText("70%", substring = true).assert(quiet)
    }

    @Test
    @Config(qualifiers = "tr-w411dp-h891dp-port", fontScale = 2.0f)
    fun showsAndSpeaksLocalizedProgressWithACancelActionThroughVerification() {
        val france = country("FR")
        var download by mutableStateOf(
            OfflineCountryDownload(
                country = france,
                roles = listOf(OfflineFileRole.BASEMAP),
                phase = OfflineDownloadPhase.WAITING_FOR_WIFI,
                totalBytes = 1_000L
            )
        )
        var showDialog by mutableStateOf(false)
        val canceled = mutableListOf<String>()
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                val coverage = HikeOfflineCoverageState(crossed = listOf(france), activeDownload = download)
                HikeOfflineCountryButton(coverage = coverage, onClick = { showDialog = true })
                if (showDialog) {
                    HikeOfflineCountryDialog(
                        coverage = coverage,
                        onDownloadCountry = {},
                        onRetryCountry = {},
                        onCancelCountry = { canceled += it },
                        onDismiss = { showDialog = false }
                    )
                }
            }
        }

        assertDownloadProgress("Wi-Fi bekleniyor", fraction = 0f)
        composeRule.runOnIdle { download = download.copy(phase = OfflineDownloadPhase.DOWNLOADING) }
        assertDownloadProgress("%0 · 0 B / 1 KB", fraction = 0f)
        composeRule.runOnIdle { download = download.copy(writtenBytes = 450L) }
        assertDownloadProgress("%45 · 450 B / 1 KB", fraction = 0.45f)
        composeRule.runOnIdle { download = download.copy(phase = OfflineDownloadPhase.WAITING_FOR_WIFI) }
        assertDownloadProgress("%45 · Wi-Fi bekleniyor", fraction = 0.45f)
        composeRule.runOnIdle { download = download.copy(phase = OfflineDownloadPhase.PAUSED_CONSERVING) }
        assertDownloadProgress(
            "%45 · Pil Tasarrufu kapanıp cihaz soğuyana kadar duraklatıldı",
            fraction = 0.45f
        )
        composeRule.runOnIdle {
            download = download.copy(phase = OfflineDownloadPhase.DOWNLOADING, writtenBytes = 700L)
        }
        assertDownloadProgress("%70 · 700 B / 1 KB", fraction = 0.70f)
        composeRule.runOnIdle { download = download.copy(phase = OfflineDownloadPhase.RETRYING) }
        assertDownloadProgress("%70 · Otomatik olarak yeniden deneniyor", fraction = 0.70f, isAnnounced = true)
        composeRule.runOnIdle { download = download.copy(phase = OfflineDownloadPhase.STARTING) }
        assertDownloadProgress("Denetleniyor…", fraction = null)
        composeRule.runOnIdle { download = download.copy(phase = OfflineDownloadPhase.CHECKING, writtenBytes = 1_000L) }
        assertDownloadProgress("Denetleniyor…", fraction = null)

        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_COUNTRY_BUTTON).performClick()
        composeRule.onNodeWithText("Denetleniyor…").assertIsDisplayed()
        composeRule.onNodeWithText("İndirmeyi İptal Et").assertIsDisplayed().performClick()
        assertThat(canceled).containsExactly("FR")
    }

    private fun assertDownloadProgress(label: String, fraction: Float?, isAnnounced: Boolean = false) {
        composeRule.onNodeWithText(label, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_COUNTRY_BUTTON)
            .assertIsDisplayed()
            .assert(hasClickAction())
            .assertContentDescriptionEquals("Haritaları çevrimdışı kullanım için kaydet")
            .assert(stateDescription(label))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Text))
            .assert(
                if (isAnnounced) {
                    SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
                } else {
                    SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion)
                }
            )
        val progress = SemanticsProperties.ProgressBarRangeInfo
        composeRule.onAllNodes(SemanticsMatcher.keyIsDefined(progress)).assertCountEquals(0)
        composeRule.onNode(SemanticsMatcher.keyIsDefined(progress), useUnmergedTree = true)
            .assert(
                SemanticsMatcher.expectValue(
                    progress,
                    fraction?.let { ProgressBarRangeInfo(it, 0f..1f) } ?: ProgressBarRangeInfo.Indeterminate
                )
            )
    }

    private fun assertLastCountryReachable() {
        val downloaded = mutableListOf<String>()
        var dismissed = 0
        setDialog(
            coverage = HikeOfflineCoverageState(
                crossed = countries,
                missing = countries,
                missingByteCounts = countries.associate { it.id to QUOTED_BYTES },
                showDialog = true
            ),
            onDownload = { downloaded += it },
            onDismiss = { dismissed++ }
        )

        // Before scrolling only the lower edge says there is more.
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_COUNTRY_DIALOG_MORE_BELOW).assertExists()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_COUNTRY_DIALOG_MORE_ABOVE).assertDoesNotExist()

        val slovenia = countries.last()
        val lastCountry = composeRule.onNodeWithText("Download ${slovenia.fullName()} · $quotedSize")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(MIN_TOUCH_TARGET)

        // At the end the upper edge says there is more above, and the title and Close stay in view.
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_COUNTRY_DIALOG_MORE_ABOVE).assertExists()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_COUNTRY_DIALOG_MORE_BELOW).assertDoesNotExist()
        composeRule.onNodeWithText("Offline Maps").assertIsDisplayed()
        composeRule.onNodeWithText("Close").assertIsDisplayed()

        lastCountry.performClick()

        assertThat(downloaded).containsExactly("SI")
        assertThat(dismissed).isEqualTo(1)
    }

    private fun setDialog(
        coverage: HikeOfflineCoverageState,
        onDownload: (String) -> Unit = {},
        onRetry: (String) -> Unit = {},
        onCancel: (String) -> Unit = {},
        onDismiss: () -> Unit = {}
    ) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeOfflineCountryDialog(
                    coverage = coverage,
                    onDownloadCountry = onDownload,
                    onRetryCountry = onRetry,
                    onCancelCountry = onCancel,
                    onDismiss = onDismiss
                )
            }
        }
    }

    private fun setButton(coverage: HikeOfflineCoverageState, onClick: () -> Unit = {}) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeOfflineCountryButton(coverage = coverage, onClick = onClick)
            }
        }
    }

    private fun stateDescription(expected: String) = SemanticsMatcher.expectValue(
        SemanticsProperties.StateDescription,
        expected
    )

    private companion object {
        const val QUOTED_BYTES = 15_000_000L
        val MIN_TOUCH_TARGET = 48.dp

        fun country(id: String) = OfflineCountry(
            id = id,
            build = "20261126",
            schema = 4,
            bounds = OfflineBounds(9.0, 46.0, 17.0, 49.0),
            files = listOf(
                OfflineCountryFile(
                    role = OfflineFileRole.BASEMAP,
                    path = "countries/$id-20261126.pmtiles",
                    byteCount = QUOTED_BYTES,
                    sha256 = "0".repeat(64),
                    minimumZoom = 0,
                    maximumZoom = 14
                )
            )
        )
    }
}
