package app.openhikes.wear.tile

import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.ModifiersBuilders

/** An element of a built tile layout, and the elements around it, outermost first. */
internal data class TileNode(val element: LayoutElement, val ancestors: List<LayoutElement>)

/** [this] and everything inside it, each with the elements around it. */
internal fun LayoutElement.tileNodes(ancestors: List<LayoutElement> = emptyList()): Sequence<TileNode> = sequence {
    yield(TileNode(this@tileNodes, ancestors))
    for (child in children) yieldAll(child.tileNodes(ancestors + this@tileNodes))
}

internal val LayoutElement.children: List<LayoutElement>
    get() = when (this) {
        is LayoutElementBuilders.Box -> contents
        is LayoutElementBuilders.Column -> contents
        is LayoutElementBuilders.Row -> contents
        else -> emptyList()
    }

internal val LayoutElement.modifiersOrNull: ModifiersBuilders.Modifiers?
    get() = when (this) {
        is LayoutElementBuilders.Box -> modifiers
        is LayoutElementBuilders.Column -> modifiers
        is LayoutElementBuilders.Row -> modifiers
        is LayoutElementBuilders.Text -> modifiers
        is LayoutElementBuilders.Spacer -> modifiers
        is LayoutElementBuilders.Image -> modifiers
        else -> null
    }

/** The description a screen reader is given for this element, or `null` when it has none. */
internal val LayoutElement.description: String?
    get() = modifiersOrNull?.semantics?.contentDescription?.value

/** Every text the layout draws. */
internal fun LayoutElement.drawnTexts(): List<String> = tileNodes()
    .mapNotNull { (it.element as? LayoutElementBuilders.Text)?.text?.value }
    .toList()

/** The element with a description of its own around the text [drawn], the nearest first, or `null`. */
internal fun LayoutElement.describedAround(drawn: String): LayoutElement? = tileNodes()
    .firstOrNull { (it.element as? LayoutElementBuilders.Text)?.text?.value == drawn }
    ?.let { node -> (node.ancestors + node.element).lastOrNull { it.description != null } }
