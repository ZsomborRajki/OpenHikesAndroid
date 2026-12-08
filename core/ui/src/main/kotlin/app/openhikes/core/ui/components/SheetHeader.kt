package app.openhikes.core.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.ui.R

private val HeaderVerticalPadding = 8.dp
private val HeaderEdgePadding = 8.dp

/** Leading inset of a title with no button before it, matching a sheet's 16dp content margin. */
private val HeaderTitleStartPadding = 16.dp
private val HeaderItemSpacing = 4.dp
private val HeaderTouchTarget = 48.dp
private val HeaderCloseCircleSize = 32.dp
private val HeaderCloseIconSize = 20.dp

/**
 * Extra trailing inset for a filled button or badge that ends a [SheetHeader]'s actions. Icon
 * buttons carry their own inner padding; a filled shape needs this to line up with the sheet's
 * 16dp content margin instead of crowding the edge.
 */
val SheetHeaderFilledActionEndPadding: Dp = HeaderTitleStartPadding - HeaderEdgePadding

/**
 * How a sheet screen is left, which decides where its button sits.
 */
enum class SheetHeaderNavigation {
    /**
     * A Close button at the trailing edge, for sheets that *show* something over the map: a hike,
     * a trail, a place, a list, settings. This is where Google Maps puts it on its place sheets.
     */
    CLOSE,

    /**
     * A Back arrow at the leading edge, for a step inside a task that has its own outcome: editing
     * a route, drawing a trail, recording. Leaving the screen is then not the same as finishing,
     * so it must not look like a Close button.
     */
    BACK
}

/**
 * The header every sheet screen shares: a one-line title, the button that leaves the screen, any
 * screen-specific [actions] beside it, and the screen's [contextActions] chip row beneath.
 *
 * Both buttons pop one route; [navigation] only picks the affordance. The title is announced as a
 * heading, and [subtitle] sits directly under it for status that belongs to the title (the
 * recording phase).
 *
 * [navigationTestTag] and [titleTestTag] keep each screen's own tags on these leaves, and
 * [navigationDescription] replaces the default *Close* / *Back* label where the screen has a more
 * exact word for it (*Cancel* on a form).
 */
@Composable
fun SheetHeader(
    title: String,
    navigation: SheetHeaderNavigation,
    onNavigate: () -> Unit,
    navigationTestTag: String,
    modifier: Modifier = Modifier,
    titleTestTag: String? = null,
    navigationEnabled: Boolean = true,
    navigationDescription: String? = null,
    contextActions: SheetContextActions = SheetContextActions(),
    subtitle: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {}
) {
    val isBack = navigation == SheetHeaderNavigation.BACK
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(HeaderItemSpacing),
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = if (isBack) HeaderEdgePadding else HeaderTitleStartPadding,
                    top = HeaderVerticalPadding,
                    end = HeaderEdgePadding,
                    bottom = HeaderVerticalPadding
                )
        ) {
            if (isBack) {
                SheetHeaderBackButton(
                    description = navigationDescription ?: stringResource(R.string.sheet_header_back),
                    testTag = navigationTestTag,
                    enabled = navigationEnabled,
                    onClick = onNavigate
                )
            }
            SheetHeaderTitle(
                title = title,
                titleTestTag = titleTestTag,
                subtitle = subtitle,
                modifier = Modifier.weight(1f)
            )
            actions()
            if (!isBack) {
                SheetHeaderCloseButton(
                    description = navigationDescription ?: stringResource(R.string.sheet_header_close),
                    testTag = navigationTestTag,
                    enabled = navigationEnabled,
                    onClick = onNavigate
                )
            }
        }
        SheetContextActionRow(actions = contextActions)
    }
}

@Composable
private fun SheetHeaderTitle(
    title: String,
    titleTestTag: String?,
    subtitle: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .semantics { heading() }
                .then(if (titleTestTag != null) Modifier.testTag(titleTestTag) else Modifier)
        )
        subtitle?.invoke()
    }
}

@Composable
private fun SheetHeaderBackButton(description: String, testTag: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .defaultMinSize(minWidth = HeaderTouchTarget, minHeight = HeaderTouchTarget)
            .testTag(testTag)
    ) {
        Icon(painter = painterResource(OpenHikesIcons.ArrowBack), contentDescription = description)
    }
}

/**
 * A small neutral circle inside a full 48dp target, so the button reads as part of the sheet's
 * chrome rather than as one of the screen's own actions beside it.
 */
@Composable
private fun SheetHeaderCloseButton(description: String, testTag: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .defaultMinSize(minWidth = HeaderTouchTarget, minHeight = HeaderTouchTarget)
            .testTag(testTag)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(HeaderCloseCircleSize)
                .background(color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = CircleShape)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Close),
                contentDescription = description,
                modifier = Modifier.size(HeaderCloseIconSize)
            )
        }
    }
}
