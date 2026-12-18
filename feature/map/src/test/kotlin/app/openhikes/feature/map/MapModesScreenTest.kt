package app.openhikes.feature.map

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.unit.Density
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.ProEntitlement
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class MapModesScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun displaysCardsSummaryHikingRoutesOfflineRowAndAttributionActions() {
        var selectedStyle: String? = null
        var hikingRoutesChoice: Boolean? = null
        var openedOfflineMaps = false
        var closed = false
        val openedUrls = mutableListOf<String>()

        val state = MapModesUiState(
            installedCountryNames = listOf("Austria", "Germany"),
            installedByteCount = 2_410_000_000L
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                MapModesScreen(
                    uiState = state,
                    onClose = { closed = true },
                    onSelectStyle = { selectedStyle = it },
                    onSetShowsHikingRoutes = { hikingRoutesChoice = it },
                    onOpenOfflineMaps = { openedOfflineMaps = true },
                    onOpenUrl = { openedUrls.add(it) }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_TITLE).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.mapStyleCard(MapStyleId.OPENHIKES)).assertIsSelected()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_STYLE_ROW).performScrollToKey(MapStyleId.OPENFREEMAP)
        composeRule.onNodeWithTag(OpenHikesTestTags.mapStyleCard(MapStyleId.OPENFREEMAP))
            .assertIsNotSelected()
            .performClick()
        assertThat(selectedStyle).isEqualTo(MapStyleId.OPENFREEMAP)

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_STYLE_ROW).performScrollToKey(MapStyleId.STADIA_OUTDOORS)
        composeRule.onNodeWithTag(OpenHikesTestTags.mapStyleCard(MapStyleId.STADIA_OUTDOORS)).assertIsNotEnabled()

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_SCREEN).performScrollToKey("hiking-routes")
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKING_ROUTES_ON).assertIsSelected()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKING_ROUTES_OFF)
            .assertIsNotSelected()
            .performClick()
        assertThat(hikingRoutesChoice).isFalse()

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_SCREEN).performScrollToKey("offline-maps")
        composeRule.onNodeWithText("Austria and Germany · 2.41 GB").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_OFFLINE_MAPS).performClick()
        assertThat(openedOfflineMaps).isTrue()

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_SCREEN).performScrollToKey("footer")
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_API_KEY_NOTE).assertIsDisplayed()
        val attributionNode = composeRule.onNodeWithTag(OpenHikesTestTags.TILE_ATTRIBUTION).fetchSemanticsNode()
        val customActions = attributionNode.config[SemanticsActions.CustomActions]
        assertThat(customActions.map { it.label }).contains("Open OpenStreetMap contributors")
        customActions.first { it.label == "Open OpenStreetMap contributors" }.action()
        assertThat(openedUrls).containsExactly("https://www.openstreetmap.org/copyright")

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_CLOSE).performClick()
        assertThat(closed).isTrue()
    }

    @Test
    fun displaysDarkAndTerrainStyleCardsWithThreeLineLabelsAndCopernicusCredit() {
        val selected = mutableListOf<String>()
        val state = MapModesUiState(
            styles = defaultStyleCards(
                selectedStyle = app.openhikes.core.model.MapStyleCatalog.openHikesTerrain,
                entitlement = ProEntitlement.ENTITLED
            ),
            selectedStyle = app.openhikes.core.model.MapStyleCatalog.openHikesTerrain
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                MapModesScreen(
                    uiState = state,
                    onClose = {},
                    onSelectStyle = { selected.add(it) },
                    onSetShowsHikingRoutes = {},
                    onOpenOfflineMaps = {},
                    onOpenUrl = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.mapStyleCard(MapStyleId.OPENHIKES_TERRAIN)).assertIsSelected()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_STYLE_ROW).performScrollToKey(MapStyleId.OPENHIKES_DARK)
        composeRule.onNodeWithTag(OpenHikesTestTags.mapStyleCard(MapStyleId.OPENHIKES_DARK)).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_STYLE_ROW).performScrollToKey(MapStyleId.OPENHIKES_TERRAIN_DARK)
        composeRule.onNodeWithTag(OpenHikesTestTags.mapStyleCard(MapStyleId.OPENHIKES_TERRAIN_DARK))
            .assertIsDisplayed()
            .performClick()
        assertThat(selected).containsExactly(MapStyleId.OPENHIKES_DARK, MapStyleId.OPENHIKES_TERRAIN_DARK).inOrder()
    }

    @Test
    fun aLockedProCardOpensThePaywallAndTheFooterSaysWhatTheLockMeans() {
        val selected = mutableListOf<String>()
        var paywallOpens = 0
        val keys = MapProviderKeys(stadiaApiKey = "s-key", thunderforestApiKey = "t-key")
        val styles = defaultStyleCards(keys = keys, entitlement = ProEntitlement.NOT_ENTITLED)
        val state = MapModesUiState(styles = styles, hasMissingApiKeyStyles = false, hasLockedStyles = true)

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                MapModesScreen(
                    uiState = state,
                    onClose = {},
                    onSelectStyle = { selected.add(it) },
                    onSetShowsHikingRoutes = {},
                    onOpenOfflineMaps = {},
                    onOpenUrl = {},
                    onOpenPaywall = { paywallOpens += 1 }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_STYLE_ROW).performScrollToKey(MapStyleId.OPENHIKES_DARK)
        composeRule.onNodeWithTag(OpenHikesTestTags.mapStyleCard(MapStyleId.OPENHIKES_DARK))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, LOCKED_DESCRIPTION))
            .assertHasClickAction()
            .performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_STYLE_ROW).performScrollToKey(MapStyleId.STADIA_OUTDOORS)
        composeRule.onNodeWithTag(OpenHikesTestTags.mapStyleCard(MapStyleId.STADIA_OUTDOORS)).performClick()
        assertThat(paywallOpens).isEqualTo(2)
        assertThat(selected).isEmpty()

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_STYLE_ROW).performScrollToKey(MapStyleId.OPENHIKES_TERRAIN)
        composeRule.onNodeWithTag(OpenHikesTestTags.mapStyleCard(MapStyleId.OPENHIKES_TERRAIN)).performClick()
        assertThat(selected).containsExactly(MapStyleId.OPENHIKES_TERRAIN)

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_SCREEN).performScrollToKey("footer")
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_PRO_NOTE)
            .assertIsDisplayed()
            .assertTextEquals("Maps with a lock need OpenHikes Pro.")
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_API_KEY_NOTE).assertDoesNotExist()
    }

    @Test
    fun aLockedChoiceStaysSelectedSaysTheFreeMapIsDrawnAndOpensThePaywall() {
        val choice = app.openhikes.core.model.MapStyleCatalog.openHikesDark
        var paywallOpens = 0
        val state = MapModesUiState(
            styles = defaultStyleCards(selectedStyle = choice, entitlement = ProEntitlement.NOT_ENTITLED),
            selectedStyle = choice,
            hasLockedStyles = true,
            lockedChoice = choice
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                MapModesScreen(
                    uiState = state,
                    onClose = {},
                    onSelectStyle = {},
                    onSetShowsHikingRoutes = {},
                    onOpenOfflineMaps = {},
                    onOpenUrl = {},
                    onOpenPaywall = { paywallOpens += 1 }
                )
            }
        }

        // The free map drawn in its place does not claim to be the choice.
        composeRule.onNodeWithTag(OpenHikesTestTags.mapStyleCard(MapStyleId.OPENHIKES)).assertIsNotSelected()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_STYLE_ROW).performScrollToKey(MapStyleId.OPENHIKES_DARK)
        composeRule.onNodeWithTag(OpenHikesTestTags.mapStyleCard(MapStyleId.OPENHIKES_DARK))
            .assertIsSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, LOCKED_DESCRIPTION))
            .performClick()
        assertThat(paywallOpens).isEqualTo(1)

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_PRO_CHOICE_NOTE)
            .assertIsDisplayed()
            .assertTextEquals(
                "OpenHikes Dark needs OpenHikes Pro, so the map shows the free OpenHikes map until you subscribe."
            )
    }

    @Test
    fun noLockedChoiceNoNote() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                MapModesScreen(
                    uiState = MapModesUiState(),
                    onClose = {},
                    onSelectStyle = {},
                    onSetShowsHikingRoutes = {},
                    onOpenOfflineMaps = {},
                    onOpenUrl = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_PRO_CHOICE_NOTE).assertDoesNotExist()
    }

    @Test
    fun whilePlayHasNotAnsweredAProCardIsDisabledAndSaysItIsChecking() {
        val styles = defaultStyleCards(entitlement = ProEntitlement.UNKNOWN)

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                MapModesScreen(
                    uiState = MapModesUiState(styles = styles),
                    onClose = {},
                    onSelectStyle = {},
                    onSetShowsHikingRoutes = {},
                    onOpenOfflineMaps = {},
                    onOpenUrl = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_STYLE_ROW).performScrollToKey(MapStyleId.OPENHIKES_DARK)
        composeRule.onNodeWithTag(OpenHikesTestTags.mapStyleCard(MapStyleId.OPENHIKES_DARK))
            .assertIsNotEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Checking your subscription."))
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_PRO_NOTE).assertDoesNotExist()
    }

    @Test
    fun theSatelliteCardNeedsTheStadiaKeyAndProBeforeItCanBeChosen() {
        val selected = mutableListOf<String>()
        var paywallOpens = 0
        val stadiaKey = MapProviderKeys(stadiaApiKey = "s-key")
        val noKey = defaultStyleCards(keys = MapProviderKeys.Empty, entitlement = ProEntitlement.ENTITLED)
        var state by mutableStateOf(MapModesUiState(styles = noKey))

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                MapModesScreen(
                    uiState = state,
                    onClose = {},
                    onSelectStyle = { selected.add(it) },
                    onSetShowsHikingRoutes = {},
                    onOpenOfflineMaps = {},
                    onOpenUrl = {},
                    onOpenPaywall = { paywallOpens += 1 }
                )
            }
        }
        val satelliteCard = composeRule.onNodeWithTag(OpenHikesTestTags.mapStyleCard(MapStyleId.STADIA_SATELLITE))

        // A build without the Stadia key cannot draw it, Pro or not.
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_STYLE_ROW).performScrollToKey(MapStyleId.STADIA_SATELLITE)
        satelliteCard
            .assert(hasText("Stadia Satellite"))
            .assertIsNotEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Needs API key"))

        // With the key, it is a Pro map: a tap opens the paywall and chooses nothing.
        state = MapModesUiState(
            styles = defaultStyleCards(keys = stadiaKey, entitlement = ProEntitlement.NOT_ENTITLED),
            hasLockedStyles = true
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_STYLE_ROW).performScrollToKey(MapStyleId.STADIA_SATELLITE)
        satelliteCard
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, LOCKED_DESCRIPTION))
            .performClick()
        assertThat(paywallOpens).isEqualTo(1)
        assertThat(selected).isEmpty()

        // With Pro, the hiker chooses it, and the summary says imagery cannot be kept offline.
        state = MapModesUiState(styles = defaultStyleCards(keys = stadiaKey, entitlement = ProEntitlement.ENTITLED))
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_STYLE_ROW).performScrollToKey(MapStyleId.STADIA_SATELLITE)
        satelliteCard.assertIsNotSelected().performClick()
        assertThat(selected).containsExactly(MapStyleId.STADIA_SATELLITE)

        val chosen = MapStyleCatalog.stadiaSatellite
        state = MapModesUiState(
            styles = defaultStyleCards(selectedStyle = chosen, keys = stadiaKey, entitlement = ProEntitlement.ENTITLED),
            selectedStyle = chosen
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_STYLE_ROW).performScrollToKey(MapStyleId.STADIA_SATELLITE)
        satelliteCard.assertIsSelected()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_STYLE_SUMMARY).assertTextEquals(
            "Satellite imagery with road and place names. Needs a connection, and can’t be saved for offline use."
        )
        assertThat(paywallOpens).isEqualTo(1)
    }

    @Test
    fun largeFontScale200PercentKeepsAllControlsDisplayed() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                OpenHikesTheme(dynamicColor = false) {
                    MapModesScreen(
                        uiState = MapModesUiState(),
                        onClose = {},
                        onSelectStyle = {},
                        onSetShowsHikingRoutes = {},
                        onOpenOfflineMaps = {},
                        onOpenUrl = {}
                    )
                }
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_TITLE).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_SCREEN).performScrollToKey("hiking-routes")
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKING_ROUTES_OFF).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKING_ROUTES_ON).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_SCREEN).performScrollToKey("offline-maps")
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_OFFLINE_MAPS).assertIsDisplayed()
    }

    private companion object {
        const val LOCKED_DESCRIPTION = "Requires OpenHikes Pro. Opens the subscription screen."
    }
}
