package app.openhikes.feature.hikes

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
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
import app.openhikes.core.ui.format.StorageSizeFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The hike's Offline Maps choices in short windows at 200% text: every country, retry and cancel
 * stays reachable, and a fully saved route reads as a status rather than a button that does nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w800dp-h400dp-land", fontScale = 2.0f)
class HikeOfflineCountryDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val countries = listOf("DE", "AT", "IT", "SI").map(::country)
    private val quotedSize = StorageSizeFormatter.formatBytes(QUOTED_BYTES)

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
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
            .performClick()
        assertThat(opened).isEqualTo(1)
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_COUNTRY_STATUS).assertDoesNotExist()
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
