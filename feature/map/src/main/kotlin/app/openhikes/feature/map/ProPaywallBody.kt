package app.openhikes.feature.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val BodyPadding = 16.dp
private val BodySpacing = 20.dp
private val PinnedOfferTopPadding = 8.dp
private val PinnedOfferBottomPadding = 12.dp

/**
 * The least of the list a pinned offer leaves showing: a touch target's height, enough to see that
 * the list is there and to drag it.
 */
private val MinListHeight = 48.dp

/**
 * The paywall under its header: what Pro gives in a scrolling list, and the offer (the price, the
 * renewal terms, Subscribe, and anything the screen has to say about buying) pinned beneath it, in
 * the sheet and in the side panel. The offer holds the one action and everything Google Play's
 * subscription policy asks to be said beside a price, so a short window must never scroll it away.
 * A divider over the offer says the list goes on under it, as Material's scrolling dialogs do, and
 * goes once the list is at its end.
 *
 * With the Google Play build's list (five maps and *Keeps OpenStreetMap Free*), Subscribe used to
 * end about 800dp down a 360dp-wide paywall, under the fold of a 360×780dp phone's expanded sheet
 * (about 670dp), and about 870dp down a landscape phone's 312dp side panel. Pinned, the offer takes
 * about 160dp there: an 800×400dp landscape phone keeps about 90dp of list above it, a 780×360dp
 * one about 50dp.
 *
 * Where the offer and [MinListHeight] of the list do not both fit, everything scrolls together
 * again, the offer back after the features ([leadingItems], then the offer, then [trailingItems]):
 * pinned there, the offer would leave the list no room or be cut off itself. Only a window with very
 * little height to spare does that, such as a landscape phone's side panel at 200% text, where the
 * offer alone is taller than the panel, and Subscribe is then a scroll away rather than out of reach.
 * The list then runs to the edge of the sheet or panel, which cuts its last line to say it goes on,
 * so it draws no divider of its own.
 *
 * The choice is made against the tallest the body has been in this window, not the height it has
 * now, so it never flips while the sheet is dragged; the paywall opens with the sheet expanded, so
 * that is the expanded sheet. A sheet dragged lower keeps the offer pinned under a shorter list.
 * The offer is measured at its full height in either place, at the same width, so the choice never
 * moves it back and forth.
 *
 * TalkBack reads the list first, then the offer: any message, the price, the terms, then Subscribe.
 */
@Composable
internal fun PaywallBody(
    leadingItems: LazyListScope.() -> Unit,
    trailingItems: LazyListScope.() -> Unit,
    offer: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier
) {
    val windowSize = LocalWindowInfo.current.containerSize
    val placement = remember(windowSize) { OfferPlacement() }
    val density = LocalDensity.current
    val spareHeight = with(density) {
        (MinListHeight + PinnedOfferTopPadding + PinnedOfferBottomPadding + DividerDefaults.Thickness).roundToPx()
    }
    val pinsOffer by remember(placement, spareHeight) { derivedStateOf { placement.pinsOffer(spareHeight) } }
    val listState = rememberLazyListState()
    val measuredOffer: @Composable (Modifier) -> Unit = { offerModifier ->
        offer(offerModifier.onSizeChanged { placement.offerHeight = it.height })
    }
    Column(modifier = modifier.onSizeChanged { placement.onBodyHeight(it.height) }) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .testTag(OpenHikesTestTags.PRO_PAYWALL_SCREEN),
            contentPadding = PaddingValues(start = BodyPadding, end = BodyPadding, bottom = BodySpacing),
            verticalArrangement = Arrangement.spacedBy(BodySpacing)
        ) {
            leadingItems()
            if (!pinsOffer) item(key = "offer") { measuredOffer(Modifier) }
            trailingItems()
        }
        if (pinsOffer) {
            ScrollEdgeDivider(isShown = { listState.canScrollForward })
            measuredOffer(
                Modifier
                    .padding(
                        start = BodyPadding,
                        top = PinnedOfferTopPadding,
                        end = BodyPadding,
                        bottom = PinnedOfferBottomPadding
                    )
                    .wrapContentHeight(align = Alignment.Top, unbounded = true)
            )
        }
    }
}

/**
 * What decides whether the offer is pinned, in pixels: its own height and the tallest the body has
 * been. Until both are known the offer is pinned, which is where it stays on any phone in portrait.
 */
@Stable
private class OfferPlacement {
    var offerHeight by mutableIntStateOf(0)
    private var tallestBody by mutableIntStateOf(0)

    fun onBodyHeight(height: Int) {
        if (height > tallestBody) tallestBody = height
    }

    fun pinsOffer(spareHeight: Int): Boolean =
        offerHeight == 0 || tallestBody == 0 || offerHeight + spareHeight <= tallestBody
}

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
