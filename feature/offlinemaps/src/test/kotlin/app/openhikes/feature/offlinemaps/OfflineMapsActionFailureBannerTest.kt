package app.openhikes.feature.offlinemaps

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.openhikes.core.common.offline.OfflineCountryManifestParser
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.OfflineCountriesState
import app.openhikes.core.model.OfflineCountryDirectoryBuilder
import app.openhikes.core.model.OfflineCountrySort
import app.openhikes.core.model.OfflineListPhase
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

/** The Offline Maps notice that an option did not save, and its way to try again. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OfflineMapsActionFailureBannerTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val seededCountries = OfflineCountryManifestParser
        .parseCatalog(TestFixtures.offlineCountriesSeedJson())
        .readableCountries

    @Test
    fun namesTheOptionThatFailedAndIsAPoliteLiveRegion() {
        val uiState = mutableStateOf(catalogUiState().copy(failedOptions = setOf(OfflineMapsOption.EXTRA_DETAIL)))
        setScreen(uiState)

        assertMessage("Couldn’t save “Extra Detail”. Check available storage and try again.")
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ACTION_FAILURE)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        // The switch still shows the saved value.
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_EXTRA_DETAIL).assertIsOn()

        uiState.value = uiState.value.copy(failedOptions = setOf(OfflineMapsOption.ELEVATION_DATA))
        assertMessage("Couldn’t save “Elevation Data”. Check available storage and try again.")

        uiState.value = uiState.value.copy(failedOptions = setOf(OfflineMapsOption.OPENHIKES_MAP))
        assertMessage("Couldn’t switch to the OpenHikes map. Check available storage and try again.")

        uiState.value = uiState.value.copy(
            failedOptions = setOf(OfflineMapsOption.EXTRA_DETAIL, OfflineMapsOption.OPENHIKES_MAP)
        )
        assertMessage("Couldn’t save your changes. Please try again.")
    }

    @Test
    fun tryAgainAndDismissAreFullSizeButtonsAndTheNoticeGoesAway() {
        val uiState = mutableStateOf(catalogUiState().copy(failedOptions = setOf(OfflineMapsOption.ELEVATION_DATA)))
        var retries = 0
        setScreen(
            uiState = uiState,
            onRetry = { retries += 1 },
            onDismiss = { uiState.value = uiState.value.copy(failedOptions = emptySet()) }
        )

        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ACTION_FAILURE_RETRY)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertThat(retries).isEqualTo(1)
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ACTION_FAILURE_DISMISS)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ACTION_FAILURE).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w800dp-h400dp")
    fun staysInViewInAShortSidePanelAtTwiceTheFontSizeWhereverTheListIsScrolled() {
        val uiState = mutableStateOf(catalogUiState().copy(failedOptions = setOf(OfflineMapsOption.EXTRA_DETAIL)))
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                OpenHikesTheme(dynamicColor = false) {
                    Box(modifier = Modifier.width(360.dp).fillMaxHeight()) {
                        Screen(uiState = uiState.value, onRetry = {}, onDismiss = {})
                    }
                }
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN).performScrollToKey("footer")
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ACTION_FAILURE).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ACTION_FAILURE_RETRY).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ACTION_FAILURE_DISMISS).assertIsDisplayed()
    }

    @Test
    fun aMessageTooLongForTheSpaceScrollsInsideTheNoticeAndLeavesTheListItsShare() {
        val longMessage = List(LONG_MESSAGE_REPEATS) { "Couldn’t save “Extra Detail”." }.joinToString(" ")
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Column(modifier = Modifier.width(360.dp).height(AVAILABLE_HEIGHT)) {
                    OfflineMapsActionFailureBanner(message = longMessage, onRetry = {}, onDismiss = {})
                    Box(modifier = Modifier.weight(1f).fillMaxWidth().testTag(LIST_STAND_IN))
                }
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ACTION_FAILURE).assert(hasScrollAction())
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ACTION_FAILURE_RETRY).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ACTION_FAILURE_DISMISS).assertIsDisplayed()
        composeRule.onNodeWithTag(LIST_STAND_IN).assertHeightIsAtLeast(AVAILABLE_HEIGHT * MIN_LIST_SHARE)
    }

    @Test
    fun aNoticeThatComesOrGoesWhileAFingerIsDownWaitsForTheFingerToLift() {
        val uiState = mutableStateOf(catalogUiState())
        setScreen(uiState)
        val list = composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN)

        list.performTouchInput { down(center) }
        uiState.value = uiState.value.copy(failedOptions = setOf(OfflineMapsOption.EXTRA_DETAIL))
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ACTION_FAILURE).assertDoesNotExist()
        list.performTouchInput { up() }
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ACTION_FAILURE).assertIsDisplayed()

        list.performTouchInput { down(center) }
        uiState.value = uiState.value.copy(failedOptions = emptySet())
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ACTION_FAILURE).assertIsDisplayed()
        list.performTouchInput { up() }
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ACTION_FAILURE).assertDoesNotExist()
    }

    private companion object {
        const val LIST_STAND_IN = "list_stand_in"
        const val LONG_MESSAGE_REPEATS = 40
        val AVAILABLE_HEIGHT = 300.dp

        /** The notice takes at most 60% of the height under search; the list keeps the rest. */
        const val MIN_LIST_SHARE = 0.4f
    }

    private fun assertMessage(expected: String) {
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_ACTION_FAILURE)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Text, listOf(AnnotatedString(expected))))
    }

    private fun setScreen(
        uiState: MutableState<OfflineMapsUiState>,
        onRetry: () -> Unit = {},
        onDismiss: () -> Unit = {}
    ) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Screen(uiState = uiState.value, onRetry = onRetry, onDismiss = onDismiss)
            }
        }
    }

    @Composable
    private fun Screen(uiState: OfflineMapsUiState, onRetry: () -> Unit, onDismiss: () -> Unit) {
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
            onRetryFailedOptions = onRetry,
            onDismissFailedOptions = onDismiss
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
            showUseOpenHikesBanner = true,
            activeMapStyleId = MapStyleId.OPENFREEMAP,
            sections = directory.sections
        )
    }
}
