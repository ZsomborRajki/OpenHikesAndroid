package app.openhikes.feature.offlinemaps

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.openhikes.core.common.offline.OfflineCountryManifestParser
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.OfflineCountriesState
import app.openhikes.core.model.OfflineCountryDirectoryBuilder
import app.openhikes.core.model.OfflineCountryExtra
import app.openhikes.core.model.OfflineCountrySort
import app.openhikes.core.model.OfflineListPhase
import app.openhikes.core.model.OfflineRemovalKind
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Offline Maps notice for a cancel or removal that did not happen: it names the area and what
 * is still there, shares the one notice with a failed option, and its Try Again and Dismiss reach
 * every failure it tells of.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OfflineMapsRemovalNoticeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val seededCountries = OfflineCountryManifestParser
        .parseCatalog(TestFixtures.offlineCountriesSeedJson())
        .readableCountries

    @Test
    fun namesTheAreaAndWhatIsStillThereInOnePoliteLiveRegion() {
        val uiState =
            mutableStateOf(catalogUiState().copy(failedRemovals = listOf(notice(OfflineRemovalKind.DELETE_COUNTRY))))
        setScreen(uiState)

        assertMessage("Couldn’t delete Austria. It’s still on this device. Check available storage and try again.")
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ACTION_FAILURE)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        uiState.value = uiState.value.copy(
            failedRemovals = listOf(notice(OfflineRemovalKind.CANCEL_DOWNLOAD).copy(downloadGoesOn = true))
        )
        assertMessage(
            "Couldn’t cancel the download of Austria. It’s still downloading. Check available storage and try again."
        )

        uiState.value = uiState.value.copy(failedRemovals = listOf(notice(OfflineRemovalKind.CANCEL_DOWNLOAD)))
        assertMessage("Couldn’t cancel the download of Austria. Check available storage and try again.")

        uiState.value = uiState.value.copy(
            failedRemovals = listOf(notice(OfflineRemovalKind.REMOVE_EXTRAS, OfflineCountryExtra.DETAIL))
        )
        assertMessage(
            "Couldn’t remove Extra Detail from Austria. It’s still on this device. " +
                "Check available storage and try again."
        )

        uiState.value = uiState.value.copy(
            failedRemovals = listOf(notice(OfflineRemovalKind.REMOVE_EXTRAS, OfflineCountryExtra.ELEVATION))
        )
        assertMessage(
            "Couldn’t remove Elevation Data from Austria. It’s still on this device. " +
                "Check available storage and try again."
        )

        uiState.value = uiState.value.copy(
            failedRemovals = listOf(
                notice(OfflineRemovalKind.REMOVE_EXTRAS, OfflineCountryExtra.DETAIL, OfflineCountryExtra.ELEVATION)
            )
        )
        assertMessage(
            "Couldn’t remove Extra Detail and Elevation Data from Austria. They’re still on this device. " +
                "Check available storage and try again."
        )
    }

    @Test
    fun failuresAtOnceShareOneNoticeWhoseButtonsReachThemAll() {
        val uiState = mutableStateOf(
            catalogUiState().copy(
                failedOptions = setOf(OfflineMapsOption.EXTRA_DETAIL),
                failedRemovals = listOf(
                    notice(OfflineRemovalKind.DELETE_COUNTRY),
                    notice(OfflineRemovalKind.CANCEL_DOWNLOAD, name = "Germany").copy(downloadGoesOn = true)
                )
            )
        )
        val calls = mutableListOf<String>()
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Screen(
                    uiState = uiState.value,
                    onRetryFailedOptions = { calls += "retry options" },
                    onDismissFailedOptions = { calls += "dismiss options" },
                    onRetryFailedRemovals = { calls += "retry removals" },
                    onDismissFailedRemovals = { calls += "dismiss removals" }
                )
            }
        }

        composeRule.onAllNodesWithTag(OpenHikesTestTags.OFFLINE_MAPS_ACTION_FAILURE).assertCountEquals(1)
        assertMessage(
            "Couldn’t save “Extra Detail”. Check available storage and try again.\n" +
                "Couldn’t delete Austria. It’s still on this device.\n" +
                "Couldn’t cancel the download of Germany. It’s still downloading.\n" +
                "Check available storage and try again."
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ACTION_FAILURE_RETRY).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ACTION_FAILURE_DISMISS).performClick()
        assertThat(calls).containsExactly("retry options", "retry removals", "dismiss options", "dismiss removals")
            .inOrder()

        // With only removals left, the buttons reach only them.
        calls.clear()
        uiState.value = uiState.value.copy(failedOptions = emptySet())
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ACTION_FAILURE_RETRY).performClick()
        assertThat(calls).containsExactly("retry removals")
    }

    @Test
    @Config(qualifiers = "w800dp-h400dp")
    fun severalFailuresStayInViewInAShortSidePanelAtTwiceTheFontSize() {
        val uiState = catalogUiState().copy(
            failedOptions = setOf(OfflineMapsOption.ELEVATION_DATA),
            failedRemovals = listOf(
                notice(OfflineRemovalKind.DELETE_COUNTRY),
                notice(OfflineRemovalKind.REMOVE_EXTRAS, OfflineCountryExtra.DETAIL, name = "Slovenia")
            )
        )
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                OpenHikesTheme(dynamicColor = false) {
                    Box(modifier = Modifier.width(360.dp).fillMaxHeight()) {
                        Screen(uiState = uiState)
                    }
                }
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("footer")
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ACTION_FAILURE).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ACTION_FAILURE_RETRY).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ACTION_FAILURE_DISMISS).assertIsDisplayed()
    }

    private fun notice(kind: OfflineRemovalKind, vararg extras: OfflineCountryExtra, name: String = "Austria") =
        OfflineRemovalNotice(kind = kind, countryName = name, extras = extras.toSet())

    private fun assertMessage(expected: String) {
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ACTION_FAILURE)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Text, listOf(AnnotatedString(expected))))
    }

    private fun setScreen(uiState: MutableState<OfflineMapsUiState>) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Screen(uiState = uiState.value)
            }
        }
    }

    @Composable
    private fun Screen(
        uiState: OfflineMapsUiState,
        onRetryFailedOptions: () -> Unit = {},
        onDismissFailedOptions: () -> Unit = {},
        onRetryFailedRemovals: () -> Unit = {},
        onDismissFailedRemovals: () -> Unit = {}
    ) {
        OfflineMapsScreen(
            uiState = uiState,
            onBack = {},
            onSearchQueryChange = {},
            onClearSearch = {},
            onSortChange = {},
            onToggleGroup = {},
            onSelectCountry = {},
            onSetIncludesDetail = {},
            onSetIncludesElevation = {},
            onUseOpenHikesMap = {},
            onDownload = {},
            onRetry = {},
            onRepair = {},
            onCancel = {},
            onDelete = {},
            onExtend = {},
            onTrim = {},
            onRefresh = {},
            onRetryFailedOptions = onRetryFailedOptions,
            onDismissFailedOptions = onDismissFailedOptions,
            onRetryFailedRemovals = onRetryFailedRemovals,
            onDismissFailedRemovals = onDismissFailedRemovals
        )
    }

    private fun catalogUiState(): OfflineMapsUiState {
        val repoState = OfflineCountriesState(
            isPrepared = true,
            listPhase = OfflineListPhase.LOADED,
            offered = seededCountries
        )
        val directory = OfflineCountryDirectoryBuilder.build(
            state = repoState,
            sort = OfflineCountrySort.NAME,
            locale = Locale.US
        )
        return OfflineMapsUiState(
            isAvailable = true,
            isPrepared = true,
            listPhase = OfflineListPhase.LOADED,
            sort = OfflineCountrySort.NAME,
            availableSorts = listOf(OfflineCountrySort.NAME, OfflineCountrySort.LARGEST),
            sections = directory.sections
        )
    }
}
