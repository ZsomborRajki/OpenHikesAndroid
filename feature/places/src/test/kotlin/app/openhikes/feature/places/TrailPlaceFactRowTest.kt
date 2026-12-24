package app.openhikes.feature.places

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailPlaceFact
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What a tap on a found place's phone number or website does, and which of them take no tap. */
@RunWith(RobolectricTestRunner::class)
class TrailPlaceFactRowTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val opened = mutableListOf<String>()

    @Test
    fun aTapDialsTheFirstOfTwoNumbers() {
        val row = show(TrailPlaceFact.Kind.PHONE, "+49 8652 4350;+49 171 1234567")

        row.assertTextEquals("Phone", "+49 8652 4350;+49 171 1234567").assertIsButton().performClick()

        assertThat(opened).containsExactly("tel:+4986524350")
    }

    @Test
    fun aTapLeavesOutTheZeroInBrackets() {
        val row = show(TrailPlaceFact.Kind.PHONE, "+43 (0)5412 66200")

        row.assertTextEquals("Phone", "+43 (0)5412 66200").assertIsButton().performClick()

        assertThat(opened).containsExactly("tel:+43541266200")
    }

    @Test
    fun aPhoneFactWithNoNumberToTellApartIsPlainText() {
        val row = show(TrailPlaceFact.Kind.PHONE, "Hut 2: ask inside")

        row.assertTextEquals("Phone", "Hut 2: ask inside").assertIsPlainText()
    }

    @Test
    fun aTapOpensTheFirstOfTwoPages() {
        val row = show(TrailPlaceFact.Kind.WEBSITE, "https://hut.example/en;https://alpenverein.example")

        row.assertTextEquals("Website", "https://hut.example/en;https://alpenverein.example")
            .assertIsButton()
            .performClick()

        assertThat(opened).containsExactly("https://hut.example/en")
    }

    @Test
    fun aWebsiteFactThatNamesNoPageIsPlainText() {
        val row = show(TrailPlaceFact.Kind.WEBSITE, "https://hut.example;alpenverein.example")

        row.assertTextEquals("Website", "https://hut.example;alpenverein.example").assertIsPlainText()
    }

    private fun show(kind: TrailPlaceFact.Kind, value: String): SemanticsNodeInteraction {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                TrailPlaceFactsAndLocationSection(
                    facts = listOf(TrailPlaceFact(kind, value)),
                    coordinate = GeoCoordinate(47.7215, 12.841363),
                    distanceUnit = DistanceUnit.METRIC,
                    openStreetMapUrl = null,
                    wikidataPlace = null,
                    onOpenUrl = { opened += it }
                )
            }
        }
        return composeRule.onNodeWithText(value)
    }

    private fun SemanticsNodeInteraction.assertIsButton(): SemanticsNodeInteraction =
        assertHasClickAction().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))

    private fun SemanticsNodeInteraction.assertIsPlainText(): SemanticsNodeInteraction =
        assertHasNoClickAction().assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Role))
}
