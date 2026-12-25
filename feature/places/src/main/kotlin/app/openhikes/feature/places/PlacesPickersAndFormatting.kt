package app.openhikes.feature.places

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.TrailPlaceFact
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.ui.R as CoreUiR
import app.openhikes.core.ui.components.TrailPlaceCoordinates
import app.openhikes.core.ui.components.iconRes
import app.openhikes.core.ui.components.labelRes
import app.openhikes.core.ui.components.tintColor
import app.openhikes.core.ui.format.CoordinateFormatter
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.format.ResourceFormatterWords
import app.openhikes.core.ui.share.PhotoShareSheet
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlinx.coroutines.flow.first

@Composable
internal fun TrailPlaceKindPickerRow(
    selected: TrailPlaceSymbol?,
    onSelect: (TrailPlaceSymbol?) -> Unit,
    modifier: Modifier = Modifier
) {
    // Retained, not saved: the kinds stay open as the phone is turned, but an edit ends with the process,
    // and a saved value would open them unasked in the next one.
    var showPickerDialog by retain { mutableStateOf(false) }
    val selectedLabel = if (selected != null) {
        stringResource(selected.labelRes())
    } else {
        stringResource(app.openhikes.core.ui.R.string.place_kind_none)
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = PlaceRowMinHeight)
            .clickable(role = Role.Button) { showPickerDialog = true }
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .semantics(mergeDescendants = true) {}
            .testTag(OpenHikesTestTags.TRAIL_PLACE_KIND_PICKER)
    ) {
        Text(
            text = stringResource(R.string.places_field_kind),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                painter = painterResource(selected.iconRes()),
                contentDescription = null,
                tint = selected.tintColor(),
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = selectedLabel,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }

    if (showPickerDialog) {
        TrailPlaceKindPickerDialog(
            selected = selected,
            onSelect = { kind ->
                showPickerDialog = false
                onSelect(kind)
            },
            onDismiss = { showPickerDialog = false }
        )
    }
}

@Composable
private fun TrailPlaceKindPickerDialog(
    selected: TrailPlaceSymbol?,
    onSelect: (TrailPlaceSymbol?) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.places_field_kind)) },
        text = {
            val scrollState = rememberScrollState()
            val selectedRow = remember { BringIntoViewRequester() }
            LaunchedEffect(selectedRow) {
                // There is nowhere to scroll to until the kinds are laid out.
                snapshotFlow { scrollState.viewportSize }.first { it > 0 }
                selectedRow.bringIntoView()
            }
            Column(
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier
                    .scrollingDialogBody(scrollState, edgeColor = DividerDefaults.color)
                    .selectableGroup()
            ) {
                (listOf(null) + TrailPlaceSymbol.entries).forEach { kind ->
                    val isSelected = kind == selected
                    KindOptionRow(
                        symbol = kind,
                        isSelected = isSelected,
                        onClick = { onSelect(kind) },
                        modifier = if (isSelected) Modifier.bringIntoViewRequester(selectedRow) else Modifier
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = PlaceRowMinHeight)
            ) {
                Text(text = stringResource(R.string.places_action_cancel))
            }
        }
    )
}

@Composable
private fun KindOptionRow(
    symbol: TrailPlaceSymbol?,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = PlaceRowMinHeight)
            .selectable(selected = isSelected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 8.dp)
    ) {
        Icon(
            painter = painterResource(symbol.iconRes()),
            contentDescription = null,
            tint = symbol.tintColor(),
            modifier = Modifier.size(20.dp)
        )
        Text(
            text = stringResource(symbol?.labelRes() ?: CoreUiR.string.place_kind_none),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        if (isSelected) {
            Icon(
                painter = painterResource(OpenHikesIcons.Check),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

/**
 * Scrolls the body of a dialog that may not all fit, in a short window or with large text, while its title
 * and buttons stay put. A line in [edgeColor] shows at an edge with more beyond it, as in Material's
 * scrolling dialogs, so that rows cut exactly at that edge still read as more to scroll to. It is only
 * drawn, so it takes no room and never widens a dialog narrower than its window.
 */
internal fun Modifier.scrollingDialogBody(scrollState: ScrollState, edgeColor: Color): Modifier = drawWithContent {
    drawContent()
    val line = Size(size.width, DividerDefaults.Thickness.toPx())
    if (scrollState.canScrollBackward) drawRect(color = edgeColor, size = line)
    if (scrollState.canScrollForward) {
        drawRect(color = edgeColor, topLeft = Offset(0f, size.height - line.height), size = line)
    }
}.verticalScroll(scrollState)

@Composable
internal fun PlaceSaveRefusalDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.places_save_refused_title)) },
        text = { Text(text = stringResource(R.string.places_save_refused_message)) },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = PlaceRowMinHeight)
            ) {
                Text(text = stringResource(R.string.places_action_close))
            }
        }
    )
}

@Composable
internal fun PlaceShareFailureDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(OpenHikesTestTags.PLACE_SHARE_ERROR_DIALOG),
        text = { Text(text = stringResource(CoreUiR.string.place_share_failed)) },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = PlaceRowMinHeight)
            ) {
                Text(text = stringResource(R.string.places_action_close))
            }
        }
    )
}

@ReadOnlyComposable
@Composable
internal fun outageMessage(outage: PlaceSearchOutage): String = when (outage) {
    PlaceSearchOutage.OFFLINE -> stringResource(R.string.places_outage_offline)
    PlaceSearchOutage.DATA_SAVER -> stringResource(R.string.places_outage_data_saver)
    PlaceSearchOutage.RATE_LIMITED -> stringResource(R.string.places_outage_rate_limited)
    PlaceSearchOutage.UNAVAILABLE -> stringResource(R.string.places_outage_unavailable)
}

@ReadOnlyComposable
@Composable
internal fun factLabel(kind: TrailPlaceFact.Kind): String = when (kind) {
    TrailPlaceFact.Kind.ELEVATION -> stringResource(R.string.places_fact_elevation)
    TrailPlaceFact.Kind.DESCRIPTION -> stringResource(R.string.places_fact_description)
    TrailPlaceFact.Kind.DRINKING_WATER -> stringResource(R.string.places_fact_drinking_water)
    TrailPlaceFact.Kind.OPENING_HOURS -> stringResource(R.string.places_fact_opening_hours)
    TrailPlaceFact.Kind.FEE -> stringResource(R.string.places_fact_fee)
    TrailPlaceFact.Kind.ACCESS -> stringResource(R.string.places_fact_access)
    TrailPlaceFact.Kind.CAPACITY -> stringResource(R.string.places_fact_capacity)
    TrailPlaceFact.Kind.OPERATOR_NAME -> stringResource(R.string.places_fact_operator)
    TrailPlaceFact.Kind.PHONE -> stringResource(R.string.places_fact_phone)
    TrailPlaceFact.Kind.WEBSITE -> stringResource(R.string.places_fact_website)
}

@ReadOnlyComposable
@Composable
internal fun formatFactValue(fact: TrailPlaceFact, distanceUnit: DistanceUnit): String = when (fact.kind) {
    TrailPlaceFact.Kind.ELEVATION -> {
        val numeric = fact.value.replace(',', '.').removeSuffix("m").trim().toDoubleOrNull()
        if (numeric != null) {
            HikeMetricsFormatter.formatElevation(numeric, distanceUnit)
        } else {
            fact.value
        }
    }
    TrailPlaceFact.Kind.DRINKING_WATER,
    TrailPlaceFact.Kind.FEE -> when (fact.value.lowercase()) {
        "yes" -> stringResource(R.string.places_fact_yes)
        "no" -> stringResource(R.string.places_fact_no)
        else -> fact.value
    }
    else -> fact.value
}

@Immutable
data class PendingPlaceShare(val title: String, val coordinate: GeoCoordinate, val osmUrl: String?)

internal data class PlaceShareState(val pending: PendingPlaceShare? = null, val hasFailed: Boolean = false)

internal fun sharePlace(
    context: Context,
    share: PendingPlaceShare,
    startActivity: (Intent) -> Unit = context::startActivity
): Boolean {
    val coords = CoordinateFormatter.toDisplayText(share.coordinate, ResourceFormatterWords(context))
    val link = share.osmUrl ?: TrailPlaceCoordinates.geoUri(share.coordinate, share.title)
    val text = "${share.title}\n$coords\n$link"
    return PhotoShareSheet.openText(
        context = context,
        text = text,
        chooserTitle = share.title,
        subject = share.title,
        startActivity = startActivity
    )
}
