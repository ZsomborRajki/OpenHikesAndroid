package app.openhikes.wear.tile

import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.ModifiersBuilders.Clickable
import androidx.wear.protolayout.material3.MaterialScope
import androidx.wear.protolayout.material3.Typography
import androidx.wear.protolayout.material3.primaryLayout
import androidx.wear.protolayout.material3.text
import androidx.wear.protolayout.material3.textEdgeButton
import androidx.wear.protolayout.modifiers.LayoutModifier
import androidx.wear.protolayout.modifiers.clearSemantics
import androidx.wear.protolayout.modifiers.clickable
import androidx.wear.protolayout.modifiers.contentDescription
import androidx.wear.protolayout.modifiers.toProtoLayoutModifiers
import androidx.wear.protolayout.types.layoutString

/**
 * Draws [content] as a Material 3 tile: the title, the walk's clock or a short sentence, its
 * distance and, where the whole line fits this screen ([TileDetailLine]), its trail, and one edge
 * button.
 *
 * **What TalkBack reads.** ProtoLayout's renderer makes every text it draws invisible to a screen
 * reader unless the element carries a description of its own, and Material 3's primary layout gives
 * one to the title and the bottom slot, but nothing in the main slot (protolayout-renderer and
 * protolayout-material3 1.4.2): the clock and the distance were never read. So the main slot's
 * column carries [PhoneRecordingTileContent.spoken], which reads the title's words, the clock, the
 * distance and the trail once, in that order, and the title gives up its own description so it is
 * not read twice. The edge button, outside that column, keeps its own description and is focused
 * on its own.
 *
 * **Opening the app.** A tap anywhere outside the button opens the app. The column opens it as well,
 * with the same action, because TalkBack never offers the whole tile's tap: the tile's root has no
 * words of its own, so a screen reader passes over it, and the hiker whose button is Pause or Resume
 * would have no way into the app. Clickable, the column is the stop TalkBack reads, and a double tap
 * on it opens the app. The renderer gives a click no label of its own, so it is announced as
 * TalkBack announces any action (`double-tap to activate`).
 *
 * @param openApp opens the watch app; the whole tile does this outside its button.
 * @param primary the button's own action, or `null` to make it open the app too.
 */
internal fun MaterialScope.phoneRecordingTileLayout(
    content: PhoneRecordingTileContent,
    openApp: Clickable,
    primary: Clickable?
): LayoutElement = primaryLayout(
    titleSlot = { text(content.title.layoutString, modifier = LayoutModifier.clearSemantics()) },
    mainSlot = {
        // In the scheme's primary color: left to its default, a text takes Material 3's baseline
        // purple whatever the scheme, the app's pine palette and the watch's dynamic colors alike.
        val headline = text(
            text = content.headline.layoutString,
            typography = if (content.detail != null) Typography.DISPLAY_SMALL else Typography.BODY_MEDIUM,
            color = colorScheme.primary,
            maxLines = HEADLINE_MAX_LINES
        )
        val detail = content.detail?.let {
            text(
                text = TileDetailLine.text(it, content.trail, TileScreen.of(deviceConfiguration)).layoutString,
                typography = Typography.BODY_SMALL,
                color = colorScheme.primary,
                maxLines = TileDetailLine.MAX_LINES
            )
        }
        LayoutElementBuilders.Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setModifiers(LayoutModifier.contentDescription(content.spoken).clickable(openApp).toProtoLayoutModifiers())
            .addContent(headline)
            .apply { if (detail != null) addContent(detail) }
            .build()
    },
    bottomSlot = {
        textEdgeButton(
            onClick = primary ?: openApp,
            modifier = LayoutModifier.contentDescription(content.primaryDescription)
        ) {
            text(content.primaryLabel.layoutString)
        }
    },
    onClick = openApp
)

private const val HEADLINE_MAX_LINES = 3
