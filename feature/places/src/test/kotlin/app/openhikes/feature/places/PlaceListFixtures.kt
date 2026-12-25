package app.openhikes.feature.places

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailPlaceAnchor
import app.openhikes.core.model.TrailPlaceAroundEntry
import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.ui.testing.OpenHikesTestTags
import org.robolectric.Shadows.shadowOf

/** Huts along a trail, enough of them to fill a phone several times over. */
internal const val HUT_COUNT = 30

/** The hut the tests open: neither on the first screen of the list nor at its end. */
internal const val TWENTIETH_HUT = 20

internal fun hut(number: Int): TrailPlaceAroundEntry = TrailPlaceAroundEntry(
    row = TrailPlaceRow(
        place = TrailPoint(
            id = "hut-$number",
            hikeId = HikeId("h1"),
            coordinate = GeoCoordinate(47.70 + number / 1_000.0, 12.84),
            name = hutName(number),
            symbol = TrailPlaceSymbol.SHELTER.rawValue
        ),
        anchor = TrailPlaceAnchor(distanceAlongRouteMeters = number * 100.0, offRouteMeters = 5.0)
    ),
    isAdded = false
)

internal fun hutName(number: Int) = "Hut ${number.toString().padStart(HUT_DIGITS, '0')}"

/** The part of a hut's row that opens its card. */
internal fun ComposeContentTestRule.hutRow(number: Int): SemanticsNodeInteraction =
    onNode(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_ROW) and hasText(hutName(number)))

/** Scrolls until the hut's row is on screen with a few more below it, and answers the row. */
internal fun ComposeContentTestRule.scrollToHut(number: Int): SemanticsNodeInteraction {
    hutRow(number + ROWS_BELOW).performScrollTo()
    return hutRow(number)
}

/** Turns TalkBack on as far as an app can tell. */
internal fun turnTalkBackOn() {
    val manager = shadowOf(
        ApplicationProvider.getApplicationContext<Context>().getSystemService(AccessibilityManager::class.java)
    )
    manager.setEnabled(true)
    manager.setTouchExplorationEnabled(true)
}

/** A phone worked by touch, where a control that is only clicked takes no focus. */
internal object TouchScreen : InputModeManager {
    override val inputMode: InputMode = InputMode.Touch

    override fun requestInputMode(inputMode: InputMode): Boolean = false
}

private const val HUT_DIGITS = 3
private const val ROWS_BELOW = 3
