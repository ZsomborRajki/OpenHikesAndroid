package app.openhikes.feature.places

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PlacesNearbyEntry
import app.openhikes.core.model.TrailPlaceAnchor
import app.openhikes.core.model.TrailPlaceAroundListing
import app.openhikes.core.model.TrailPlaceOsm
import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.ui.testing.OpenHikesTestTags
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

/** Huts along a trail, enough of them to fill a phone several times over. */
internal const val HUT_COUNT = 30

/** The hut the tests open: neither on the first screen of the list nor at its end. */
internal const val TWENTIETH_HUT = 20

/**
 * A hut's row as a search found it, or as the hike holds it once it is added, which gives it an id
 * of the hike's own.
 */
internal fun hut(number: Int, isAdded: Boolean = false, offRouteMeters: Double = ON_TRAIL_METERS): TrailPlaceRow =
    TrailPlaceRow(
        place = TrailPoint(
            id = if (isAdded) "h1:osm-node-$number" else "osm-node-$number",
            hikeId = HikeId("h1"),
            coordinate = GeoCoordinate(TRAILHEAD.latitude + number / 1_000.0, TRAILHEAD.longitude),
            name = hutName(number),
            symbol = TrailPlaceSymbol.SHELTER.rawValue,
            osm = TrailPlaceOsm(elementType = "node", elementId = number.toLong())
        ),
        anchor = TrailPlaceAnchor(distanceAlongRouteMeters = number * 100.0, offRouteMeters = offRouteMeters)
    )

/** Which hut the id of a row is about, added or not. */
internal fun hutNumber(placeId: String): Int = placeId.substringAfterLast('-').toInt()

/** The huts of *Places Around Trail*, on the trail and near it, some of them [added] to the hike. */
internal fun hutsAround(onTrail: List<Int>, nearby: List<Int>, added: Set<Int>): TrailPlaceAroundListing {
    val rows = onTrail.map { hut(it, isAdded = it in added) } +
        nearby.map { hut(it, isAdded = it in added, offRouteMeters = NEARBY_METERS) }
    val (held, candidates) = rows.partition { hutNumber(it.id) in added }
    return TrailPlaceAroundListing.from(held = held, candidates = candidates)
}

/** The huts of *Places Nearby*, nearest first, some of them [added] to the hike. */
internal fun hutsNearby(huts: List<Int>, added: Set<Int>): List<PlacesNearbyEntry> {
    val (held, candidates) = huts.partition { it in added }
    return PlacesNearbyEntry.sorted(
        held = held.map { hut(it, isAdded = true) },
        candidates = candidates.map(::hut),
        origin = TRAILHEAD
    )
}

internal fun hutName(number: Int) = "Hut ${number.toString().padStart(HUT_DIGITS, '0')}"

/** The part of a hut's row that opens its card. */
internal fun ComposeContentTestRule.hutRow(number: Int): SemanticsNodeInteraction =
    onNode(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_ROW) and hasText(hutName(number)))

/** Scrolls until the hut's row is on screen with a few more below it, and answers the row. */
internal fun ComposeContentTestRule.scrollToHut(number: Int): SemanticsNodeInteraction {
    hutRow(number + ROWS_BELOW).performScrollTo()
    return hutRow(number)
}

/** Turns TalkBack on as far as an app and Compose can tell, so TalkBack would be told of what has focus. */
internal fun turnTalkBackOn() = with(accessibilityManager()) {
    setEnabled(true)
    setTouchExplorationEnabled(true)
    setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
}

/** The semantics ids of what TalkBack was told has taken the focus, which is what it follows, in order. */
internal fun controlsReportedFocused(): List<Int> = accessibilityManager().sentAccessibilityEvents
    .filter { event -> event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED }
    // A node inside a view is named by the upper half of its source, which Android keeps hidden.
    .map { event -> (ReflectionHelpers.callInstanceMethod<Long>(event, "getSourceNodeId") shr Int.SIZE_BITS).toInt() }

private fun accessibilityManager() = shadowOf(
    ApplicationProvider.getApplicationContext<Context>().getSystemService(AccessibilityManager::class.java)
)

/** A phone worked by touch, where a control that is only clicked takes no focus. */
internal object TouchScreen : InputModeManager {
    override val inputMode: InputMode = InputMode.Touch

    override fun requestInputMode(inputMode: InputMode): Boolean = false
}

/** What the list hands on to a sheet around it as the hiker's own scrolling. */
internal class SheetScroll : NestedScrollConnection {
    val deltas = mutableListOf<Offset>()

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source == NestedScrollSource.UserInput) deltas += available
        return Offset.Zero
    }
}

private val TRAILHEAD = GeoCoordinate(47.70, 12.84)
private const val ON_TRAIL_METERS = 5.0
private const val NEARBY_METERS = 300.0
private const val HUT_DIGITS = 3
private const val ROWS_BELOW = 3
