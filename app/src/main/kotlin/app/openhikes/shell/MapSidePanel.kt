package app.openhikes.shell

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.min
import app.openhikes.core.designsystem.theme.mapSheetSurface
import app.openhikes.core.ui.testing.OpenHikesTestTags

internal val SidePanelOuterPadding = 12.dp
private val PanelInnerTopPadding = 16.dp
private val FullHeightInnerTopPadding = 8.dp
private val PanelMaxWidth = 360.dp
private val PanelCornerRadius = 28.dp
private val PanelElevation = 6.dp
private const val PANEL_MAX_WIDTH_FRACTION = 0.42f

/**
 * Computes the docked side panel's target width while guaranteeing the live map always keeps
 * at least half of the window.
 */
fun calculateSidePanelWidth(availableWidth: Dp): Dp = min(PanelMaxWidth, availableWidth * PANEL_MAX_WIDTH_FRACTION)

/**
 * Docked leading-edge panel hosting the shared Navigation 3 content beside the live map
 * in landscape phone, unfolded foldable, and tablet windows.
 *
 * It floats clear of the window's edges. With [fillsHeight] it grows out to them, behind the system
 * bars, for Settings. Its trailing edge, which the map is framed against, stays where it is.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MapSidePanel(
    modifier: Modifier = Modifier,
    fillsHeight: Boolean = false,
    onPanelEdgeChanged: (Dp) -> Unit = {},
    content: @Composable () -> Unit
) {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val insets = WindowInsets.safeDrawing.asPaddingValues()
    val growth = animateFloatAsState(
        targetValue = if (fillsHeight) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "panelGrowth"
    )

    BoxWithConstraints(
        modifier = modifier.fillMaxSize().consumeWindowInsets(insets),
        contentAlignment = Alignment.TopStart
    ) {
        val startInset = insets.calculateStartPadding(layoutDirection)
        val roomBetweenInsets = maxWidth - startInset - insets.calculateEndPadding(layoutDirection)
        val floatingStart = startInset + SidePanelOuterPadding
        val panelWidth = calculateSidePanelWidth(roomBetweenInsets - SidePanelOuterPadding * 2)
        Box(
            modifier = Modifier
                .width(floatingStart + panelWidth)
                .fillMaxHeight()
                .onGloballyPositioned { coordinates ->
                    val bounds = coordinates.boundsInRoot()
                    val rootWidth = coordinates.parentLayoutCoordinates?.parentCoordinates?.size?.width
                        ?: coordinates.parentLayoutCoordinates?.size?.width
                        ?: 0
                    val edgePx = if (layoutDirection == LayoutDirection.Rtl) {
                        (rootWidth.toFloat() - bounds.left).coerceAtLeast(0f)
                    } else {
                        bounds.right.coerceAtLeast(0f)
                    }
                    onPanelEdgeChanged(with(density) { edgePx.toDp() })
                }
        ) {
            PanelSurface(growth = growth, startInset = startInset, insets = insets, content = content)
        }
    }
}

/** The spring can overshoot, but the panel must stay inside the window. */
private val State<Float>.panelFraction: Float get() = value.coerceIn(0f, 1f)

/** Padding reads the spring during measurement, keeping the panel and its content out of the animation. */
private class PanelPadding(
    val growth: State<Float>,
    val floating: PaddingValues,
    val full: PaddingValues = PaddingValues()
) : PaddingValues {
    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp = lerp(
        floating.calculateLeftPadding(layoutDirection),
        full.calculateLeftPadding(layoutDirection),
        growth.panelFraction
    )

    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp = lerp(
        floating.calculateRightPadding(layoutDirection),
        full.calculateRightPadding(layoutDirection),
        growth.panelFraction
    )

    override fun calculateTopPadding(): Dp =
        lerp(floating.calculateTopPadding(), full.calculateTopPadding(), growth.panelFraction)

    override fun calculateBottomPadding(): Dp =
        lerp(floating.calculateBottomPadding(), full.calculateBottomPadding(), growth.panelFraction)
}

@Composable
private fun PanelSurface(growth: State<Float>, startInset: Dp, insets: PaddingValues, content: @Composable () -> Unit) {
    val topInset = insets.calculateTopPadding()
    val bottomInset = insets.calculateBottomPadding()
    val outer = PanelPadding(
        growth = growth,
        floating = PaddingValues(
            start = startInset + SidePanelOuterPadding,
            top = topInset + SidePanelOuterPadding,
            bottom = bottomInset + SidePanelOuterPadding
        )
    )
    val inner = PanelPadding(
        growth = growth,
        floating = PaddingValues(top = PanelInnerTopPadding),
        full = PaddingValues(start = startInset, top = topInset + FullHeightInnerTopPadding, bottom = bottomInset)
    )
    Surface(
        color = MaterialTheme.colorScheme.mapSheetSurface,
        modifier = Modifier
            .padding(outer)
            .fillMaxSize()
            .graphicsLayer {
                shape = RoundedCornerShape(lerp(PanelCornerRadius, 0.dp, growth.panelFraction))
                shadowElevation = PanelElevation.toPx()
                clip = true
            }
            .testTag(OpenHikesTestTags.MAP_SIDE_PANEL)
    ) {
        Box(modifier = Modifier.fillMaxSize().padding(inner)) { content() }
    }
}
