package app.openhikes.core.map

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.ui.components.TrailPlaceRowContent
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** TalkBack reads a place's pin by the name its list row shows, in the phone's language. */
@RunWith(RobolectricTestRunner::class)
class PlacePinNameTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var language by mutableStateOf("de")

    @Test
    fun anUnnamedSpringIsCalledTheSameOnItsPinAndInItsRowAndFollowsTheLanguage() {
        showPinAndRow(place(name = "", symbol = TrailPlaceSymbol.WATER.rawValue))
        assertPinAndRowSay("Wasser")

        // The overlay a ViewModel published before the change is still the one on the map.
        language = "fr"
        assertPinAndRowSay("Eau")
    }

    @Test
    fun anUnnamedPlaceOfNoKnownKindIsAPlaceInThePhonesLanguage() {
        showPinAndRow(place(name = " ", symbol = "Flag, Blue"))
        assertPinAndRowSay("Ort")
    }

    @Test
    fun aPlaceWithANameKeepsItInEveryLanguage() {
        showPinAndRow(place(name = "Thumsee Spring", symbol = TrailPlaceSymbol.WATER.rawValue))
        assertPinAndRowSay("Thumsee Spring")

        language = "fr"
        assertPinAndRowSay("Thumsee Spring")
    }

    private fun assertPinAndRowSay(name: String) {
        composeRule.onNodeWithTag(PIN_TAG).assertContentDescriptionEquals(name)
        composeRule.onNodeWithText(name).assertIsDisplayed()
    }

    private fun showPinAndRow(place: TrailPoint) {
        val pin = MapPlacePin(
            id = place.id,
            coordinate = place.coordinate,
            symbol = place.symbolKind,
            name = place.name
        )
        composeRule.setContent {
            CompositionLocalProvider(LocalContext provides contextIn(language)) {
                OpenHikesTheme(dynamicColor = false) {
                    Column(modifier = Modifier.size(300.dp)) {
                        PlacePinTarget(
                            pin = pin,
                            alpha = 1f,
                            testTag = PIN_TAG,
                            targets = remember { MapMarkerTargets() },
                            stackIndex = 0,
                            usablePadding = PaddingValues(),
                            onClick = {}
                        )
                        TrailPlaceRowContent(
                            row = TrailPlaceRow(place = place, anchor = null),
                            distanceUnit = DistanceUnit.METRIC
                        )
                    }
                }
            }
        }
    }

    private fun contextIn(language: String): Context {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val configuration = Configuration(base.resources.configuration).apply {
            setLocales(LocaleList.forLanguageTags(language))
        }
        return base.createConfigurationContext(configuration)
    }

    private fun place(name: String, symbol: String) = TrailPoint(
        id = "spring",
        hikeId = HikeId("h1"),
        coordinate = GeoCoordinate(47.7190, 12.8310),
        name = name,
        symbol = symbol
    )

    private companion object {
        const val PIN_TAG = "pin"
    }
}
