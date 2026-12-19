package app.openhikes.feature.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.MultiContentMeasurePolicy
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openhikes.core.ui.components.LocalRoomToExpand
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val BodyPadding = 16.dp
private val BodySpacing = 20.dp
private val OfferTopPadding = 8.dp
private val OfferBottomPadding = 12.dp

/**
 * The paywall under its header: what Pro gives ([list]) and the offer ([offer]: anything the screen
 * has to say about buying, the price, the renewal terms and Subscribe), arranged one of two ways.
 * The offer holds the one action and everything Google Play's subscription policy asks to be said
 * beside a price, so neither arrangement ever leaves it below the fold when the paywall opens or
 * when it changes.
 *
 * - **Pinned:** the list scrolls above the offer, which sits at the bottom of the sheet or side
 *   panel, or right under the list's end where the whole list fits above it. A divider over the
 *   offer says the list goes on under it, as Material's scrolling dialogs do, and goes once the
 *   list is at its end. TalkBack reads the list, then the offer.
 * - **Offer first:** where the offer and a strip of list at least [minListHeight] tall do not both
 *   fit, the offer leads and everything scrolls together: the price and Subscribe are the first
 *   thing on screen, with what they buy under them. A strip that showed less than a whole feature
 *   row would hide what the price buys, and an offer pinned under no list would leave the features
 *   out of reach. TalkBack reads in the same order it is shown: the offer, then the list.
 *
 * The choice is made in one measure pass from the offer as it is now, measured at its full height,
 * against the room the body has at rest: the side panel's, or the expanded sheet's however far the
 * sheet is from it ([LocalRoomToExpand]). So the arrangement is a function of the window and the
 * paywall's state alone. A message that arrives or goes re-decides it in the frame it is laid out,
 * and the sheet being dragged or settling never flips it, nor recomposes anything here. With the
 * Google Play build's list (five maps and *Keeps OpenStreetMap Free*) at 1x, a 360×780dp phone
 * pins the offer; an 800×400dp or 780×360dp landscape phone, half a split screen and any landscape
 * panel at 200% text lead with it.
 *
 * Whenever the offer changes after the paywall opens (a price arriving, a purchase failing or
 * waiting, a restore failing), it is brought back into view, so a hiker who had scrolled down into
 * the features sees why Subscribe changed; its message is a live region, so TalkBack says it too.
 */
@Composable
internal fun PaywallBody(
    offerKey: Any?,
    list: @Composable ColumnScope.() -> Unit,
    offer: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    val listScroll = rememberScrollState()
    val offerInView = remember { BringIntoViewRequester() }
    BringChangedOfferIntoView(offerKey, offerInView)
    val roomToExpand = LocalRoomToExpand.current
    val minListHeight = minListHeight()
    // Kept across recompositions: a new policy would re-measure the body for nothing.
    val measurePolicy = remember(roomToExpand, minListHeight) { offerPlacement(roomToExpand, minListHeight) }
    Layout(
        contents = listOf(
            {
                Column(
                    modifier = Modifier
                        .testTag(OpenHikesTestTags.PRO_PAYWALL_LIST)
                        .semantics { isTraversalGroup = true }
                        .verticalScroll(listScroll)
                        .padding(start = BodyPadding, end = BodyPadding, bottom = BodySpacing),
                    verticalArrangement = Arrangement.spacedBy(BodySpacing),
                    content = list
                )
            },
            { ScrollEdgeDivider(isShown = { listScroll.canScrollForward }) },
            {
                // Its top padding is the offer's own, so bringing it into view shows that too.
                Box(
                    modifier = Modifier
                        .bringIntoViewRequester(offerInView)
                        .padding(start = BodyPadding, top = OfferTopPadding, end = BodyPadding)
                ) { offer() }
            }
        ),
        // The body is given its room as a fixed height, and the scroll keeps that as the least
        // height of what it scrolls, so the room is known while measuring inside the scroll.
        modifier = modifier
            .testTag(OpenHikesTestTags.PRO_PAYWALL_SCREEN)
            .fillMaxHeight()
            .verticalScroll(rememberScrollState()),
        measurePolicy = measurePolicy
    )
}

/**
 * Pins the offer (the third content) under the list (the first) with the divider (the second)
 * between them, or leads with it, as [PaywallBody] says, deciding in the pass that measures it.
 */
private fun offerPlacement(roomToExpand: () -> Int, minListHeight: Dp) =
    MultiContentMeasurePolicy { (listMeasurables, dividerMeasurables, offerMeasurables), constraints ->
        val width = constraints.maxWidth
        val room = constraints.minHeight
        // A sheet lowered until the header takes all its room shows none of the body: nothing to
        // arrange, and the room at rest cannot be told from a room of nothing.
        if (room == 0) return@MultiContentMeasurePolicy layout(width, 0) {}
        val offerPlaceable = offerMeasurables.single().measure(Constraints(minWidth = width, maxWidth = width))
        val divider = DividerDefaults.Thickness.roundToPx()
        val pinnedOffer = divider + offerPlaceable.height + OfferBottomPadding.roundToPx()
        if (pinnedOffer + minListHeight.roundToPx() <= room + roomToExpand()) {
            // At a lower detent the list shrinks; if the offer itself no longer fits, the body
            // scrolls to it. A list shorter than its room (a tablet's panel, a build that sells
            // fewer maps) keeps the offer right under its end rather than across empty space.
            val listRoom = (room - pinnedOffer).coerceAtLeast(0)
            val listPlaceable = listMeasurables.single().measure(
                Constraints(minWidth = width, maxWidth = width, minHeight = 0, maxHeight = listRoom)
            )
            val listHeight = listPlaceable.height
            val edge = dividerMeasurables.single().measure(Constraints.fixed(width, divider))
            layout(width, maxOf(room, listHeight + pinnedOffer)) {
                listPlaceable.place(0, 0)
                edge.place(0, listHeight)
                offerPlaceable.place(0, listHeight + divider)
            }
        } else {
            // The list at its full height: the body scrolls, not the list.
            val listPlaceable = listMeasurables.single().measure(
                Constraints.fitPrioritizingWidth(width, width, 0, Constraints.Infinity - 1)
            )
            val listTop = offerPlaceable.height + BodySpacing.roundToPx()
            layout(width, maxOf(room, listTop + listPlaceable.height)) {
                offerPlaceable.place(0, 0)
                listPlaceable.place(0, listTop)
            }
        }
    }

/**
 * Brings the offer into view whenever [offerKey] changes after the paywall opened: all of it where
 * it fits, and where it is taller than the room, its top, which says why Subscribe changed.
 */
@Composable
private fun BringChangedOfferIntoView(offerKey: Any?, offerInView: BringIntoViewRequester) {
    val shownOffer = remember { ShownOffer(offerKey) }
    LaunchedEffect(offerKey) {
        if (shownOffer.key != offerKey) {
            shownOffer.key = offerKey
            // Laid out first, so the offer is brought into view at its new height.
            withFrameNanos {}
            offerInView.bringIntoView()
            offerInView.bringIntoView(OfferTop)
        }
    }
}

/**
 * The least of the list a pinned offer leaves showing: one whole feature row (a map's name and a
 * three-line summary) at the hiker's text size, so the strip above the price always shows something
 * it buys once scrolled, never a sliver cut through a row.
 */
@Composable
private fun minListHeight(): Dp {
    val typography = MaterialTheme.typography
    return with(LocalDensity.current) {
        typography.titleMedium.lineHeight.toDp() + typography.bodySmall.lineHeight.toDp() * SUMMARY_LINES
    }
}

/** The most lines a map's summary wraps to on the narrowest panel. */
private const val SUMMARY_LINES = 3

/** The offer's first pixel row, in its own coordinates. */
private val OfferTop = Rect(0f, 0f, 1f, 1f)

/** The offer the paywall last showed, to bring a changed one into view. */
private class ShownOffer(var key: Any?)

/**
 * A divider on the offer's top edge while the list goes on under it. It always takes its height, so
 * the list does not move when it shows.
 */
@Composable
private fun ScrollEdgeDivider(isShown: () -> Boolean) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(DividerDefaults.Thickness)
    ) {
        if (isShown()) HorizontalDivider(modifier = Modifier.testTag(OpenHikesTestTags.PRO_PAYWALL_MORE_BELOW))
    }
}
