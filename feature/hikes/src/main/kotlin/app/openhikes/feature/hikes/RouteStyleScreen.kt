package app.openhikes.feature.hikes

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.RouteLinePattern
import app.openhikes.core.model.RouteStyleUpdate
import app.openhikes.core.model.RouteTint
import app.openhikes.core.ui.R as CoreUiR
import app.openhikes.core.ui.components.RouteColoringPicker
import app.openhikes.core.ui.components.RoutePatternSwatch
import app.openhikes.core.ui.components.SheetHeader
import app.openhikes.core.ui.components.SheetHeaderNavigation
import app.openhikes.core.ui.components.announced
import app.openhikes.core.ui.haptics.withChoiceHaptics
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.core.ui.testing.RouteStyleTestTags
import app.openhikes.core.ui.theme.OpenHikesMapLand
import app.openhikes.core.ui.theme.isDrawnDark
import app.openhikes.core.ui.theme.parseHexColorOrDefault
import kotlin.math.roundToInt

private val StyleHorizontalPadding = 16.dp
private val StyleSectionSpacing = 16.dp
private val TouchTargetMinSize = 48.dp
private val SwatchSize = 40.dp
private val SwatchSelectedBorder = 2.5.dp
private val PatternChipCorner = 14.dp
private val LabelCaptionGap = 12.dp
private val LabelCaptionStackGap = 4.dp
private const val WIDTH_SLIDER_STEPS = 10
private const val LIGHT_COLOR_LUMINANCE = 0.55f

/** A mid gray that keeps over 4.5 to 1 against both halves of the map default swatch. */
private val MapDefaultCheckTint = Color(0xFF767676)

/**
 * Stateful route styling destination scoped to [hikeId].
 */
@Composable
fun RouteStyleRoute(
    hikeId: HikeId,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: RouteStyleViewModel = hiltViewModel<RouteStyleViewModel, RouteStyleViewModel.Factory>(
        key = hikeId.value
    ) { factory ->
        factory.create(hikeId.value)
    }
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    RouteStyleScreen(
        uiState = uiState,
        onBack = onBack,
        onTintSelected = viewModel::onTintSelected,
        onBorderSelected = viewModel::onBorderSelected,
        onWidthChanged = viewModel::onWidthChanged,
        onPatternSelected = viewModel::onPatternSelected,
        onRouteColoringSelected = viewModel::onRouteColoringSelected,
        onDismissError = viewModel::onDismissError,
        modifier = modifier
    )
}

/**
 * Stateless route styling screen for picking color, border, width, dash/chevron pattern, and
 * app-wide route coloring mode.
 *
 * The line is shown as the map draws it ([RouteStyleUiState.mapChrome]): a border nobody picked
 * is black over a map drawn light and white over one drawn dark, and the pattern swatches stand on
 * the map's own land. The first border swatch gives a picked border back to the map.
 */
@Composable
fun RouteStyleScreen(
    uiState: RouteStyleUiState,
    onBack: () -> Unit,
    onTintSelected: (String) -> Unit,
    onBorderSelected: (String) -> Unit,
    onWidthChanged: (Double) -> Unit,
    onPatternSelected: (RouteLinePattern) -> Unit,
    modifier: Modifier = Modifier,
    onRouteColoringSelected: (RouteColoring) -> Unit = {},
    onDismissError: () -> Unit = {}
) {
    val mapIsDark = uiState.mapChrome.isDrawnDark()
    Column(modifier = modifier.fillMaxSize()) {
        RouteStyleTopBar(onBack = onBack)
        if (uiState.hasSaveError) {
            RouteStyleErrorBanner(failureCount = uiState.saveFailureCount, onDismiss = onDismissError)
        }
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxSize()
                .testTag(OpenHikesTestTags.ROUTE_STYLE_SCREEN),
            contentPadding = PaddingValues(
                start = StyleHorizontalPadding,
                end = StyleHorizontalPadding,
                bottom = StyleSectionSpacing
            ),
            verticalArrangement = Arrangement.spacedBy(StyleSectionSpacing)
        ) {
            item(key = "colors") {
                ColorsSection(
                    selectedTintHex = uiState.tintHex,
                    selectedBorderHex = uiState.borderHex,
                    onTintSelected = onTintSelected,
                    onBorderSelected = onBorderSelected
                )
            }
            item(key = "line") {
                LineSection(
                    widthDp = uiState.widthDp,
                    selectedPattern = uiState.linePattern,
                    tintHex = uiState.tintHex,
                    borderHex = uiState.borderHex,
                    mapIsDark = mapIsDark,
                    onWidthChanged = onWidthChanged,
                    onPatternSelected = withChoiceHaptics(uiState.linePattern, onPatternSelected)
                )
            }
            item(key = "all_hikes") {
                HikeSectionCard(title = stringResource(CoreUiR.string.route_coloring_section_all_hikes)) {
                    RouteColoringPicker(
                        selectedColoring = uiState.routeColoring,
                        onSelectColoring = onRouteColoringSelected,
                        modifier = Modifier.padding(StyleHorizontalPadding)
                    )
                }
            }
        }
    }
}

@Composable
private fun RouteStyleTopBar(onBack: () -> Unit) {
    SheetHeader(
        title = stringResource(R.string.route_style_title),
        navigation = SheetHeaderNavigation.BACK,
        onNavigate = onBack,
        navigationTestTag = OpenHikesTestTags.ROUTE_STYLE_BACK
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColorsSection(
    selectedTintHex: String,
    selectedBorderHex: String,
    onTintSelected: (String) -> Unit,
    onBorderSelected: (String) -> Unit
) {
    HikeSectionCard(title = stringResource(R.string.route_style_section_colors)) {
        Column(
            modifier = Modifier.padding(StyleHorizontalPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.route_style_line_color),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                RouteTint.Swatch.entries.forEach { swatch ->
                    val hex = swatch.hex
                    ColorSwatchButton(
                        fill = SwatchFill.Solid(parseHexColorOrDefault(hex, Color.Green)),
                        isSelected = selectedTintHex.equals(hex, ignoreCase = true),
                        description = stringResource(
                            R.string.route_style_color_swatch_description,
                            stringResource(swatch.nameResource())
                        ),
                        onClick = { onTintSelected(hex) },
                        testTag = OpenHikesTestTags.routeColorSwatch(hex)
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            BorderSwatchesBlock(selectedBorderHex = selectedBorderHex, onBorderSelected = onBorderSelected)
        }
    }
}

/**
 * The border swatches, the first of which leaves the border to the map: black over a map drawn
 * light and white over one drawn dark, drawn half one and half the other. Picking it gives a
 * picked border, black included, back to the map, so it follows the map again.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BorderSwatchesBlock(selectedBorderHex: String, onBorderSelected: (String) -> Unit) {
    val selectedSwatch = RouteBorder.matchingSwatch(selectedBorderHex)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        LabelWithCaption(
            label = {
                Text(
                    text = stringResource(R.string.route_style_border_color),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
            },
            caption = {
                Text(
                    text = borderLabel(selectedSwatch ?: selectedBorderHex),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag(RouteStyleTestTags.ROUTE_BORDER_CAPTION)
                )
            }
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            RouteBorder.borderSwatches.forEach { borderHex ->
                val fill = when (borderHex) {
                    RouteBorder.NONE_HEX -> SwatchFill.MapDefault
                    RouteBorder.TRANSPARENT_HEX -> SwatchFill.Solid(MaterialTheme.colorScheme.surfaceVariant)
                    else -> SwatchFill.Solid(parseHexColorOrDefault(borderHex, Color.Black))
                }
                ColorSwatchButton(
                    fill = fill,
                    isSelected = borderHex == selectedSwatch,
                    description = borderLabel(borderHex),
                    onClick = { onBorderSelected(borderHex) },
                    testTag = OpenHikesTestTags.routeBorderSwatch(borderHex)
                )
            }
        }
    }
}

/**
 * A label with its caption at the end of the same line while both fit on it whole, and the caption
 * under the label, with the full width, once they do not: a long caption, a large font or a narrow
 * panel. Sharing the line regardless left the caption the room the label leaves, which in German at
 * 200% in a side panel was under 30 dp, and it wrapped into a column of letters.
 */
@Composable
private fun LabelWithCaption(label: @Composable () -> Unit, caption: @Composable () -> Unit) {
    Layout(
        contents = listOf(label, caption),
        modifier = Modifier.fillMaxWidth()
    ) { (labelMeasurables, captionMeasurables), constraints ->
        val gap = LabelCaptionGap.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val labelPlaceable = labelMeasurables.first().measure(loose)
        val captionMeasurable = captionMeasurables.first()
        val captionOneLine = captionMeasurable.maxIntrinsicWidth(constraints.maxHeight)
        val sharesLine = labelPlaceable.width + gap + captionOneLine <= constraints.maxWidth
        val captionPlaceable = captionMeasurable.measure(loose)
        val width = constraints.maxWidth
        if (sharesLine) {
            val height = maxOf(labelPlaceable.height, captionPlaceable.height)
            layout(width, height) {
                labelPlaceable.placeRelative(0, (height - labelPlaceable.height) / 2)
                captionPlaceable.placeRelative(width - captionPlaceable.width, (height - captionPlaceable.height) / 2)
            }
        } else {
            val stackGap = LabelCaptionStackGap.roundToPx()
            layout(width, labelPlaceable.height + stackGap + captionPlaceable.height) {
                labelPlaceable.placeRelative(0, 0)
                captionPlaceable.placeRelative(0, labelPlaceable.height + stackGap)
            }
        }
    }
}

/** What a color swatch is filled with. */
@Immutable
private sealed interface SwatchFill {
    data class Solid(val color: Color) : SwatchFill

    /** Black and white side by side: the border the map picks, whichever it is drawn. */
    data object MapDefault : SwatchFill
}

@Composable
private fun ColorSwatchButton(
    fill: SwatchFill,
    isSelected: Boolean,
    description: String,
    onClick: () -> Unit,
    testTag: String
) {
    val borderStroke = if (isSelected) {
        BorderStroke(SwatchSelectedBorder, MaterialTheme.colorScheme.primary)
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    }
    val checkTint = when (fill) {
        is SwatchFill.Solid -> if (fill.color.luminance() > LIGHT_COLOR_LUMINANCE) Color.Black else Color.White
        SwatchFill.MapDefault -> MapDefaultCheckTint
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(TouchTargetMinSize)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = description
                selected = isSelected
            }
            .testTag(testTag)
    ) {
        Surface(
            color = (fill as? SwatchFill.Solid)?.color ?: Color.Transparent,
            shape = CircleShape,
            border = borderStroke,
            modifier = Modifier.size(SwatchSize)
        ) {
            val halves = if (fill == SwatchFill.MapDefault) Modifier.drawBehind { drawMapDefaultHalves() } else Modifier
            Box(contentAlignment = Alignment.Center, modifier = halves) {
                if (isSelected) {
                    Icon(
                        painter = painterResource(OpenHikesIcons.Check),
                        contentDescription = null,
                        tint = checkTint,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

/** Black on the left half and white on the right, split on a level, pixel-aligned edge. */
private fun DrawScope.drawMapDefaultHalves() {
    val half = (size.width / 2f).roundToInt().toFloat()
    drawRect(Color.Black, size = Size(half, size.height))
    drawRect(Color.White, topLeft = Offset(half, 0f), size = Size(size.width - half, size.height))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LineSection(
    widthDp: Double,
    selectedPattern: RouteLinePattern,
    tintHex: String,
    borderHex: String,
    mapIsDark: Boolean,
    onWidthChanged: (Double) -> Unit,
    onPatternSelected: (RouteLinePattern) -> Unit
) {
    HikeSectionCard(title = stringResource(R.string.route_style_section_line)) {
        Column(
            modifier = Modifier.padding(StyleHorizontalPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            LineWidthBlock(widthDp = widthDp, onWidthChanged = onWidthChanged)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            PatternSelectorBlock(
                selectedPattern = selectedPattern,
                tintHex = tintHex,
                borderHex = borderHex,
                mapIsDark = mapIsDark,
                onPatternSelected = onPatternSelected
            )
        }
    }
}

@Composable
private fun LineWidthBlock(widthDp: Double, onWidthChanged: (Double) -> Unit) {
    val label = stringResource(R.string.route_style_line_width)
    val width = stringResource(R.string.route_style_width_value, widthDp.roundToInt())
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = width,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        val minWidth = RouteStyleUpdate.MIN_ROUTE_WIDTH_DP.toFloat()
        val maxWidth = RouteStyleUpdate.MAX_ROUTE_WIDTH_DP.toFloat()
        val widthRange = minWidth..maxWidth
        val sliderState = remember(widthRange) {
            SliderState(
                value = widthDp.toFloat(),
                steps = WIDTH_SLIDER_STEPS,
                trackRange = widthRange
            )
        }
        sliderState.value = widthDp.toFloat()
        Slider(
            state = sliderState,
            onValueChange = { onWidthChanged(it.roundToInt().toDouble()) },
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    contentDescription = label
                    stateDescription = width
                }
                .testTag(OpenHikesTestTags.ROUTE_WIDTH_SLIDER)
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PatternSelectorBlock(
    selectedPattern: RouteLinePattern,
    tintHex: String,
    borderHex: String,
    mapIsDark: Boolean,
    onPatternSelected: (RouteLinePattern) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.route_style_pattern_label),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = patternLabel(selectedPattern),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag(OpenHikesTestTags.ROUTE_PATTERN_CAPTION)
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            RouteLinePattern.displayOrder.forEach { pattern ->
                PatternChip(
                    pattern = pattern,
                    isSelected = pattern == selectedPattern,
                    tintHex = tintHex,
                    borderHex = borderHex,
                    mapIsDark = mapIsDark,
                    onClick = { onPatternSelected(pattern) }
                )
            }
        }
    }
}

/**
 * A pattern swatch on the map's own land, so its line and border read as they do on the map. The
 * chip is never filled with a selection color, which would stand under the line in place of the
 * map: the selection is the ring round it and the caption above.
 */
@Composable
private fun PatternChip(
    pattern: RouteLinePattern,
    isSelected: Boolean,
    tintHex: String,
    borderHex: String,
    mapIsDark: Boolean,
    onClick: () -> Unit
) {
    val label = patternLabel(pattern)
    Surface(
        color = OpenHikesMapLand.of(mapIsDark),
        shape = RoundedCornerShape(PatternChipCorner),
        border = if (isSelected) {
            BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
        } else {
            BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        },
        modifier = Modifier
            .defaultMinSize(minWidth = TouchTargetMinSize, minHeight = TouchTargetMinSize)
            .clip(RoundedCornerShape(PatternChipCorner))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = label
                selected = isSelected
            }
            .testTag(OpenHikesTestTags.routePattern(pattern.id))
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp)
        ) {
            RoutePatternSwatch(
                pattern = pattern,
                tintHex = tintHex,
                borderHex = borderHex,
                mapIsDark = mapIsDark
            )
        }
    }
}

/**
 * TalkBack reads the message out as it appears, and again when another change does not save either,
 * which a new [failureCount] tells.
 */
@Composable
private fun RouteStyleErrorBanner(failureCount: Int, onDismiss: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = StyleHorizontalPadding, vertical = 4.dp)
            .testTag(OpenHikesTestTags.HIKE_ACTION_ERROR)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = stringResource(R.string.hikes_save_failed_error),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier
                    .weight(1f)
                    .announced(occurrence = failureCount)
            )
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = TouchTargetMinSize)
            ) {
                Text(
                    text = stringResource(R.string.hikes_error_dismiss),
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
        }
    }
}

@Composable
private fun borderLabel(borderHex: String): String = when (borderHex) {
    RouteBorder.NONE_HEX -> stringResource(R.string.route_style_border_default)
    RouteBorder.TRANSPARENT_HEX -> stringResource(R.string.route_style_border_none)
    RouteBorder.BLACK_HEX -> stringResource(R.string.route_style_border_black)
    RouteBorder.WHITE_HEX -> stringResource(R.string.route_style_border_white)
    RouteBorder.CHARCOAL_HEX -> stringResource(R.string.route_style_border_charcoal)
    else -> stringResource(R.string.route_style_border_custom)
}

@Composable
private fun patternLabel(pattern: RouteLinePattern): String = when (pattern) {
    RouteLinePattern.SOLID -> stringResource(R.string.route_pattern_solid)
    RouteLinePattern.DIRECTIONAL -> stringResource(R.string.route_pattern_directional)
    RouteLinePattern.DASHED -> stringResource(R.string.route_pattern_dashed)
    RouteLinePattern.DOTTED -> stringResource(R.string.route_pattern_dotted)
    RouteLinePattern.ARROWHEADS -> stringResource(R.string.route_pattern_arrowheads)
}
