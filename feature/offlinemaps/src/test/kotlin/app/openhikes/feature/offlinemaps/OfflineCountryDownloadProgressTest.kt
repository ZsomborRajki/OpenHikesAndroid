package app.openhikes.feature.offlinemaps

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertValueEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.openhikes.core.common.offline.OfflineCountryManifestParser
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.OfflineCountryDownload
import app.openhikes.core.model.OfflineCountryEntry
import app.openhikes.core.model.OfflineDownloadPhase
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OfflineCountryDownloadProgressTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun ringLabelAndCancelActionTrackTheDownloadThroughPolicyChangesAndChecking() {
        val france = OfflineCountryManifestParser.parseCatalog(TestFixtures.offlineCountriesSeedJson())
            .readableCountries.first { it.id == "FR" }
        val entry = OfflineCountryEntry(france, "France", "France", byteCount = 1_000L)
        var download by mutableStateOf(
            OfflineCountryDownload(
                country = france,
                roles = listOf(OfflineFileRole.BASEMAP),
                phase = OfflineDownloadPhase.WAITING_FOR_WIFI,
                totalBytes = entry.byteCount
            )
        )
        var canceled = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                OfflineCountryRow(
                    entry = entry,
                    namesCountry = true,
                    installedRecord = null,
                    download = download,
                    needsRepair = false,
                    isSelected = false,
                    onSelect = {},
                    onDownload = {},
                    onRetry = {},
                    onRepair = {},
                    onCancel = { canceled++ },
                    onDelete = {}
                )
            }
        }

        assertProgress("Waiting for Wi-Fi", fraction = 0f)
        composeRule.runOnIdle { download = download.copy(phase = OfflineDownloadPhase.PAUSED_CONSERVING) }
        assertProgress("Paused until Battery Saver is off and the device is cool", fraction = 0f)
        composeRule.runOnIdle { download = download.copy(phase = OfflineDownloadPhase.DOWNLOADING) }
        assertProgress("0% · 0 B of 1 KB", fraction = 0f)
        composeRule.runOnIdle { download = download.copy(writtenBytes = 450L) }
        assertProgress("45% · 450 B of 1 KB", fraction = 0.45f)
        composeRule.runOnIdle { download = download.copy(phase = OfflineDownloadPhase.WAITING_FOR_WIFI) }
        assertProgress("45% · Waiting for Wi-Fi", fraction = 0.45f)
        composeRule.runOnIdle { download = download.copy(phase = OfflineDownloadPhase.PAUSED_CONSERVING) }
        assertProgress("45% · Paused until Battery Saver is off and the device is cool", fraction = 0.45f)
        composeRule.runOnIdle {
            download = download.copy(phase = OfflineDownloadPhase.DOWNLOADING, writtenBytes = 700L)
        }
        assertProgress("70% · 700 B of 1 KB", fraction = 0.70f)
        // A connection error: TalkBack says once that it goes on by itself, and nothing on a tick.
        composeRule.runOnIdle { download = download.copy(phase = OfflineDownloadPhase.RETRYING) }
        assertProgress("70% · Trying again automatically", fraction = 0.70f, isAnnounced = true)
        composeRule.runOnIdle { download = download.copy(phase = OfflineDownloadPhase.DOWNLOADING) }
        assertProgress("70% · 700 B of 1 KB", fraction = 0.70f)
        // Try Again while the server's list is read: under way in the row, with Cancel in reach.
        composeRule.runOnIdle { download = download.copy(phase = OfflineDownloadPhase.STARTING) }
        assertProgress("Checking…", fraction = null)
        composeRule.runOnIdle { download = download.copy(phase = OfflineDownloadPhase.CHECKING, writtenBytes = 1_000L) }
        assertProgress("Checking…", fraction = null)

        composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountryAction("FR")).performClick()
        assertThat(canceled).isEqualTo(1)
    }

    private fun assertProgress(label: String, fraction: Float?, isAnnounced: Boolean = false) {
        composeRule.onNodeWithText(label, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountry("FR")).assertTextEquals("France")
        composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountryAction("FR"))
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Cancel Download")
            .assertValueEquals(label)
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
}
