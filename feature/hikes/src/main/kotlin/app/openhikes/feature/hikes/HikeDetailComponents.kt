package app.openhikes.feature.hikes

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.model.MapChrome
import app.openhikes.core.model.RouteShape
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.ui.components.JunctionWarningsNotice
import app.openhikes.core.ui.components.RoutePatternSwatch
import app.openhikes.core.ui.components.SheetContextActions
import app.openhikes.core.ui.components.SheetHeader
import app.openhikes.core.ui.components.SheetHeaderNavigation
import app.openhikes.core.ui.components.rememberTypedText
import app.openhikes.core.ui.components.routeSwatchGround
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.format.label
import app.openhikes.core.ui.format.uppercaseForLabel
import app.openhikes.core.ui.navigation.HikeDetailMapActions
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.core.ui.theme.isDrawnDark
import app.openhikes.core.ui.theme.parseHexColorOrDefault
import app.openhikes.core.ui.theme.toOpaque
import java.time.ZoneId

private val SectionPaddingHorizontal = 16.dp
private val CardCornerRadius = 24.dp
private val RowMinHeight = 52.dp
private val TouchTargetMinSize = 48.dp
private val CardSpacing = 12.dp
private val RowHorizontalPadding = 16.dp
private val RowVerticalPadding = 12.dp
private val HeaderLineSpacing = 4.dp
private val HeaderDotSize = 10.sp
private val HeaderDotSpacing = 6.dp
private const val ACCESSIBILITY_FONT_SCALE_THRESHOLD = 1.5f
private val RouteSwatchWidth = 44.dp
private val RouteSwatchHeight = 24.dp
private val RouteSwatchGroundShape = RoundedCornerShape(6.dp)

/** The weather, the walk toggle and Close stay pinned. Only the compact shell takes the chips onto the map. */
@Composable
internal fun HikeDetailTopBar(
    uiState: HikeDetailUiState,
    sheetActions: SheetContextActions,
    onBack: () -> Unit,
    onToggleWalk: () -> Unit,
    modifier: Modifier = Modifier,
    mapActions: HikeDetailMapActions? = null,
    weatherChip: @Composable (about: WeatherSubject) -> Unit = {}
) {
    mapActions?.Publish(uiState.hikeId, sheetActions)
    SheetHeader(
        title = uiState.hike?.displayTitle.orEmpty(),
        navigation = SheetHeaderNavigation.CLOSE,
        onNavigate = onBack,
        navigationTestTag = OpenHikesTestTags.HIKE_DETAIL_BACK,
        modifier = modifier,
        titleTestTag = OpenHikesTestTags.HIKE_DETAIL_TITLE,
        contextActions = if (mapActions == null) sheetActions else SheetContextActions()
    ) {
        if (uiState.hike != null) {
            WeatherSubject.trail(uiState.hike)?.let { weatherChip(it) }
            WalkToggleTopBarButton(
                phase = if (uiState.isWalkingThisHike) uiState.walkSession.controlPhase else null,
                enabled = !uiState.isWalkingOtherHike && !uiState.isRecordingActive,
                onClick = onToggleWalk
            )
        }
    }
    if (mapActions != null) {
        sheetActions.junctionWarnings?.let { JunctionWarningsNotice(action = it) }
    }
}

@Composable
internal fun HikeDetailHeader(
    hike: Hike,
    shape: RouteShape?,
    statistics: HikeRouteStatistics?,
    zoneId: ZoneId,
    is24Hour: Boolean,
    isRenaming: Boolean,
    titleDraft: () -> String,
    onTitleDraftChange: (String) -> Unit,
    onCommitRename: () -> Unit,
    onCancelRename: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(CardSpacing)) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(HeaderLineSpacing)) {
            Text(
                text = hike.displayTitle,
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            HikeHeaderSubtitle(hike, shape, statistics, zoneId, is24Hour)
        }
        if (isRenaming) {
            RenameTitleEditor(
                draft = titleDraft,
                onDraftChange = onTitleDraftChange,
                onCommit = onCommitRename,
                onCancel = onCancelRename
            )
        }
    }
}

/**
 * The line under a hike's name, as on iOS: a dot of the hike's colour, what kind of line it is, then
 * when it was hiked.
 */
@Composable
private fun HikeHeaderSubtitle(
    hike: Hike,
    shape: RouteShape?,
    statistics: HikeRouteStatistics?,
    zoneId: ZoneId,
    is24Hour: Boolean
) {
    val whenHiked = HikeDetailWords.whenHiked(
        dateEpochMillis = hike.dateEpochMillis,
        statistics = statistics,
        locale = LocalConfiguration.current.locales[0],
        zoneId = zoneId,
        is24Hour = is24Hour
    )
    Row(
        horizontalArrangement = Arrangement.spacedBy(HeaderDotSpacing),
        modifier = Modifier.testTag(OpenHikesTestTags.HIKE_DETAIL_SUBTITLE).semantics(mergeDescendants = true) {}
    ) {
        Box(
            modifier = Modifier
                // Stands on the first line of the text and grows with it, about a capital's height.
                .alignBy { it.measuredHeight }
                .size(with(LocalDensity.current) { HeaderDotSize.toDp() })
                .background(
                    color = parseHexColorOrDefault(hike.tintHex, MaterialTheme.colorScheme.primary).toOpaque(),
                    shape = CircleShape
                )
        )
        Text(
            text = listOfNotNull(shape?.let { stringResource(it.label) }, whenHiked).joinToString(" · "),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.alignByBaseline()
        )
    }
}

@Composable
private fun RenameTitleEditor(
    draft: () -> String,
    onDraftChange: (String) -> Unit,
    onCommit: () -> Unit,
    onCancel: () -> Unit
) {
    val typedTitle = rememberTypedText(ownerText = draft, onTextChange = onDraftChange)
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(CardCornerRadius),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(RowHorizontalPadding),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedTextField(
                state = typedTitle.state,
                inputTransformation = typedTitle.report,
                lineLimits = TextFieldLineLimits.SingleLine,
                label = { Text(stringResource(R.string.hike_detail_rename_label)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                onKeyboardAction = { onCommit() },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(OpenHikesTestTags.HIKE_TITLE_FIELD)
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .defaultMinSize(minHeight = TouchTargetMinSize)
                        .testTag(OpenHikesTestTags.HIKE_RENAME_CANCEL_BUTTON)
                ) {
                    Text(stringResource(R.string.hike_detail_rename_cancel))
                }
                Spacer(modifier = Modifier.width(8.dp))
                FilledTonalButton(
                    onClick = onCommit,
                    modifier = Modifier.testTag(OpenHikesTestTags.HIKE_RENAME_SAVE_BUTTON)
                ) {
                    Text(stringResource(R.string.hike_detail_rename_save))
                }
            }
        }
    }
}

@Composable
internal fun HikeDetailActionsRow(
    onZoomToRoute: () -> Unit,
    onShareAction: (HikeShareAction) -> Unit,
    hasPhotos: Boolean = false,
    isPreparingShare: Boolean = false,
    offlineCoverage: HikeOfflineCoverageState = HikeOfflineCoverageState(),
    onOpenOfflineDialog: () -> Unit = {},
    canSharePicture: Boolean = false,
    onSharePicture: () -> Unit = {},
    watchSend: HikeWatchSendControl = HikeWatchSendControl.None
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilledTonalButton(
                onClick = onZoomToRoute,
                modifier = Modifier
                    .weight(1f)
                    .testTag(OpenHikesTestTags.HIKE_ZOOM_BUTTON)
            ) {
                Icon(
                    painter = painterResource(OpenHikesIcons.FitScreen),
                    contentDescription = null,
                    modifier = Modifier.size(ButtonDefaults.IconSize)
                )
                Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                // A translation too long for half the row wraps rather than being cut off.
                Text(text = stringResource(R.string.hike_detail_zoom_to_route), textAlign = TextAlign.Center)
            }
            HikeShareMenuButton(
                hasPhotos = hasPhotos,
                isPreparing = isPreparingShare,
                onShareAction = onShareAction,
                modifier = Modifier.weight(1f),
                canSharePicture = canSharePicture,
                onSharePicture = onSharePicture
            )
        }
        if (offlineCoverage.isOpenHikesMap && offlineCoverage.crossed.isNotEmpty()) {
            HikeOfflineCountryButton(
                coverage = offlineCoverage,
                onClick = onOpenOfflineDialog,
                modifier = Modifier.fillMaxWidth()
            )
        }
        // Read here, in its own leaf, so a watch coming into reach redraws only this button.
        val watchSendState by watchSend.state.collectAsStateWithLifecycle()
        HikeSendToWatchButton(state = watchSendState, onSend = watchSend.onSend)
    }
}

@Composable
internal fun HikeHeadlineStatsStrip(hike: Hike, statistics: HikeRouteStatistics?, distanceUnit: DistanceUnit) {
    val distanceText = HikeMetricsFormatter.formatDistance(hike.distanceMeters, distanceUnit)
    val gainText = statistics?.elevationGainMeters?.let {
        HikeMetricsFormatter.formatElevation(it, distanceUnit)
    }
    val durationText = (statistics?.durationSeconds ?: hike.durationSeconds)?.let {
        HikeMetricsFormatter.formatDuration(it)
    }

    val items = buildList {
        add(HeadlineStat(stringResource(R.string.hike_detail_stat_distance), distanceText))
        if (gainText != null) add(HeadlineStat(stringResource(R.string.hike_detail_stat_gain), gainText))
        if (durationText != null) add(HeadlineStat(stringResource(R.string.hike_detail_stat_duration), durationText))
    }
    HeadlineStatsStrip(items)
}

/** One figure of a [HeadlineStatsStrip], with an optional test tag on its merged item. */
internal data class HeadlineStat(val label: String, val value: String, val testTag: String? = null)

/**
 * A hike's headline figures side by side, or one under another at large font scales so no value
 * is cut short.
 */
@Composable
internal fun HeadlineStatsStrip(items: List<HeadlineStat>) {
    val isLargeFont = LocalDensity.current.fontScale >= ACCESSIBILITY_FONT_SCALE_THRESHOLD
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(CardCornerRadius),
        modifier = Modifier.fillMaxWidth()
    ) {
        if (isLargeFont) {
            Column(
                modifier = Modifier.padding(RowHorizontalPadding),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items.forEach { stat -> HeadlineStatItem(stat = stat) }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(RowHorizontalPadding),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items.forEach { stat ->
                    HeadlineStatItem(stat = stat, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun HeadlineStatItem(stat: HeadlineStat, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .semantics(mergeDescendants = true) {}
            .then(if (stat.testTag != null) Modifier.testTag(stat.testTag) else Modifier),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = stat.label.uppercaseForLabel(LocalConfiguration.current.locales[0]),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = stat.value,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
internal fun HikeStatisticsCard(statistics: HikeRouteStatistics, distanceUnit: DistanceUnit) {
    val rows = buildList {
        statistics.movingDurationSeconds?.let {
            add(stringResource(R.string.hike_detail_stat_moving_time) to HikeMetricsFormatter.formatDuration(it))
        }
        statistics.elevationLossMeters?.let {
            add(
                stringResource(R.string.hike_detail_stat_elevation_loss) to
                    HikeMetricsFormatter.formatElevation(it, distanceUnit)
            )
        }
        statistics.maxElevationMeters?.let {
            add(
                stringResource(R.string.hike_detail_stat_high_point) to
                    HikeMetricsFormatter.formatElevation(it, distanceUnit)
            )
        }
        statistics.minElevationMeters?.let {
            add(
                stringResource(R.string.hike_detail_stat_low_point) to
                    HikeMetricsFormatter.formatElevation(it, distanceUnit)
            )
        }
        statistics.averageSpeedMps?.let {
            add(
                stringResource(R.string.hike_detail_stat_avg_speed) to
                    HikeMetricsFormatter.formatSpeed(it, distanceUnit)
            )
        }
        statistics.movingAverageSpeedMps?.let {
            add(
                stringResource(R.string.hike_detail_stat_moving_speed) to
                    HikeMetricsFormatter.formatSpeed(it, distanceUnit)
            )
        }
        statistics.maxSpeedMps?.let {
            add(
                stringResource(R.string.hike_detail_stat_max_speed) to
                    HikeMetricsFormatter.formatSpeed(it, distanceUnit)
            )
        }
        add(stringResource(R.string.hike_detail_stat_points) to statistics.pointCount.toString())
    }
    if (rows.isEmpty()) return

    HikeSectionCard(title = stringResource(R.string.hike_detail_section_statistics)) {
        rows.forEachIndexed { index, (label, value) ->
            if (index > 0) CardDivider()
            KeyValueRow(label = label, value = value)
        }
    }
}

@Composable
internal fun HikeAboutCard(hike: Hike) {
    val rows = buildList {
        hike.trackDescription?.let { add(stringResource(R.string.hike_detail_about_description) to it) }
        hike.author?.let { add(stringResource(R.string.hike_detail_about_author) to it) }
        hike.keywords?.let { add(stringResource(R.string.hike_detail_about_keywords) to it) }
    }
    if (rows.isEmpty()) return

    HikeSectionCard(title = stringResource(R.string.hike_detail_section_about)) {
        rows.forEachIndexed { index, (label, value) ->
            if (index > 0) CardDivider()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) {}
                    .padding(horizontal = RowHorizontalPadding, vertical = RowVerticalPadding),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

/**
 * The Route Style row, with the hike's line as the map draws it: in a border nobody picked drawn
 * the map's way, on the map's own land, so a white border for a dark map reads on a light sheet.
 * Under it, while the hike keeps map tiles or is keeping them, the [HikeKeptTilesRow].
 */
@Composable
internal fun HikeOnMapCard(
    hike: Hike,
    mapChrome: MapChrome,
    onOpenRouteStyle: () -> Unit,
    keptTiles: HikeKeptTilesState = HikeKeptTilesState(),
    onDeleteKeptTiles: () -> Unit = {}
) {
    val mapIsDark = mapChrome.isDrawnDark()
    HikeSectionCard(title = stringResource(R.string.hike_detail_section_on_map)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = RowMinHeight)
                .clickable(role = Role.Button, onClick = onOpenRouteStyle)
                .semantics(mergeDescendants = true) {}
                .padding(horizontal = RowHorizontalPadding, vertical = RowVerticalPadding)
                .testTag(OpenHikesTestTags.ROUTE_STYLE_ROW),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Palette),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = stringResource(R.string.hike_detail_route_style),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            RoutePatternSwatch(
                pattern = hike.linePattern,
                tintHex = hike.tintHex,
                borderHex = hike.routeBorderHex,
                mapIsDark = mapIsDark,
                modifier = Modifier
                    .routeSwatchGround(mapIsDark, RouteSwatchGroundShape)
                    .size(RouteSwatchWidth, RouteSwatchHeight)
            )
            Icon(
                painter = painterResource(OpenHikesIcons.ChevronRight),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (keptTiles.isShown) {
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant,
                modifier = Modifier.padding(horizontal = RowHorizontalPadding)
            )
            HikeKeptTilesRow(keptTiles = keptTiles, onDelete = onDeleteKeptTiles)
        }
    }
}

@Composable
internal fun HikeClosingActionsCard(
    onStartRename: () -> Unit,
    onRequestDelete: () -> Unit,
    showEditRoute: Boolean = false,
    onOpenRouteEdit: () -> Unit = {}
) {
    HikeSectionCard(title = null) {
        if (showEditRoute) {
            ActionMenuRow(
                label = stringResource(R.string.hike_detail_edit_route),
                iconRes = OpenHikesIcons.Route,
                tint = MaterialTheme.colorScheme.onSurface,
                onClick = onOpenRouteEdit,
                testTag = OpenHikesTestTags.HIKE_EDIT_ROUTE,
                showChevron = true
            )
            CardDivider()
        }
        ActionMenuRow(
            label = stringResource(R.string.hike_detail_rename_hike),
            iconRes = OpenHikesIcons.Edit,
            tint = MaterialTheme.colorScheme.onSurface,
            onClick = onStartRename,
            testTag = OpenHikesTestTags.HIKE_RENAME_BUTTON
        )
        CardDivider()
        ActionMenuRow(
            label = stringResource(R.string.hike_detail_delete_hike),
            iconRes = OpenHikesIcons.Delete,
            tint = MaterialTheme.colorScheme.error,
            onClick = onRequestDelete,
            testTag = OpenHikesTestTags.HIKE_DELETE_BUTTON
        )
    }
}

@Composable
private fun ActionMenuRow(
    label: String,
    iconRes: Int,
    tint: Color,
    onClick: () -> Unit,
    testTag: String,
    showChevron: Boolean = false
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = RowMinHeight)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = label }
            .padding(horizontal = RowHorizontalPadding, vertical = RowVerticalPadding)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(painter = painterResource(iconRes), contentDescription = null, tint = tint)
        Text(text = label, style = MaterialTheme.typography.titleMedium, color = tint, modifier = Modifier.weight(1f))
        if (showChevron) {
            Icon(
                painter = painterResource(OpenHikesIcons.ChevronRight),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun HikeSectionCard(title: String?, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        if (title != null) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .padding(horizontal = 4.dp, vertical = 6.dp)
                    .semantics { heading() }
            )
        }
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(CardCornerRadius),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(content = content)
        }
    }
}

@Composable
private fun KeyValueRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = RowMinHeight)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = RowHorizontalPadding, vertical = RowVerticalPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun CardDivider() {
    HorizontalDivider(
        color = MaterialTheme.colorScheme.outlineVariant,
        modifier = Modifier.padding(horizontal = SectionPaddingHorizontal)
    )
}
