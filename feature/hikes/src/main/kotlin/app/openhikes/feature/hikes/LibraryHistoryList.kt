package app.openhikes.feature.hikes

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.ui.components.HikeLineLookup
import app.openhikes.core.ui.components.HikeRow
import app.openhikes.core.ui.components.HikeRowOuting
import app.openhikes.core.ui.components.LibraryUnavailableNotice
import app.openhikes.core.ui.testing.OpenHikesTestTags
import java.util.Locale

private val HistoryRowGap = 12.dp
private val HistoryHeaderTopPadding = 8.dp
private val HistoryHeaderInset = 4.dp
private val HistoryListBottomPadding = 20.dp
private val HistoryCardCornerRadius = 24.dp
private val HistoryCardPadding = 20.dp
private val HistoryCardGap = 10.dp
private val HistoryCardIconSize = 28.dp
private val HistoryLoadingPadding = 24.dp

/**
 * What is happening now, above the History's months: the hike being recorded or walked, pinned
 * as it is above the hikes, because it is the thing under way and no activity yet.
 */
@Immutable
internal data class LibraryHistoryPinnedHike(
    val hike: HikeSummary,
    val isRecording: Boolean,
    val walkPhase: TrailWalkPhase?,
    val isSelected: Boolean = false
) {
    companion object {
        /** The hike [uiState] pins above the hikes, if any, as the History pins it. */
        fun of(uiState: HikeLibraryUiState): LibraryHistoryPinnedHike? {
            val activeId = uiState.activeHikeId
            return uiState.hikes.firstOrNull { it.id == activeId }?.let { hike ->
                LibraryHistoryPinnedHike(
                    hike = hike,
                    isRecording = hike.id == uiState.recordingHikeId,
                    walkPhase = if (hike.id == uiState.walkedHikeId) uiState.walkedPhase else null,
                    isSelected = hike.id == uiState.selectedHikeId
                )
            }
        }
    }
}

/**
 * The library's *History*: the hiker's activities newest first, a month to a section, each row the
 * trail's line, its name, and the activity's own day, distance and time, with the ring of how much
 * of its trail a walk covered. A walk's row opens its summary and any other row the hike.
 *
 * Lazy, with every month and row keyed by what it is rather than where it stands, so a read that
 * adds a walk keeps the list where the hiker left it, and so does a restore of the screen's state,
 * even before the read that brings its rows back ([LibraryHistoryListPosition]). Rows offer nothing
 * on a long press: a walk's row is one time a trail was hiked, and deleting the trail from it would
 * take every other walk along it too.
 */
@Suppress("LongParameterList")
@Composable
internal fun LibraryHistoryList(
    content: LibraryHistoryContent,
    distanceUnit: DistanceUnit,
    pinned: LibraryHistoryPinnedHike?,
    onOpenHike: (HikeId) -> Unit,
    onOpenWalk: (HikeId, String) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    lines: HikeLineLookup<HikeId> = HikeLineLookup.None
) {
    val listState = rememberLibraryHistoryListState(content = content, pinned = pinned)
    val configuration = LocalConfiguration.current
    val locale = remember(configuration) { configuration.locales.get(0) ?: Locale.getDefault() }
    // Built once for the language, so rows scrolling in build no date formats.
    val text = remember(locale) { LibraryHistoryText(locale) }
    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.LIBRARY_HISTORY_LIST),
        contentPadding = PaddingValues(bottom = HistoryListBottomPadding),
        verticalArrangement = Arrangement.spacedBy(HistoryRowGap)
    ) {
        pinned?.let { active ->
            item(key = historyPinnedItemKey(active), contentType = "pinned") {
                HikeRow(
                    hike = active.hike,
                    distanceUnit = distanceUnit,
                    isSelected = active.isSelected,
                    walkPhase = active.walkPhase,
                    isRecording = active.isRecording,
                    isPinned = true,
                    onClick = { onOpenHike(active.hike.id) },
                    lines = lines
                )
            }
        }
        when (content) {
            LibraryHistoryContent.Loading -> item(key = HISTORY_LOADING_ITEM_KEY, contentType = "notice") {
                HistoryLoading()
            }
            LibraryHistoryContent.Failed -> item(key = HISTORY_FAILED_ITEM_KEY, contentType = "notice") {
                HistoryFailedCard(onRetry = onRetry)
            }
            LibraryHistoryContent.Unavailable -> item(key = HISTORY_UNAVAILABLE_ITEM_KEY, contentType = "notice") {
                LibraryUnavailableNotice()
            }
            is LibraryHistoryContent.Read -> if (content.months.isEmpty()) {
                item(key = HISTORY_EMPTY_ITEM_KEY, contentType = "notice") { HistoryEmptyCard() }
            } else {
                historyMonths(
                    months = content.months,
                    distanceUnit = distanceUnit,
                    text = text,
                    onOpenHike = onOpenHike,
                    onOpenWalk = onOpenWalk,
                    lines = lines
                )
            }
        }
    }
}

@Suppress("LongParameterList")
private fun LazyListScope.historyMonths(
    months: List<LibraryHistoryMonthSection>,
    distanceUnit: DistanceUnit,
    text: LibraryHistoryText,
    onOpenHike: (HikeId) -> Unit,
    onOpenWalk: (HikeId, String) -> Unit,
    lines: HikeLineLookup<HikeId>
) {
    months.forEach { month ->
        item(key = month.key, contentType = "month") {
            HistoryMonthHeader(month = month, text = text)
        }
        items(items = month.rows, key = { it.key }, contentType = { "row" }) { row ->
            HistoryRow(
                row = row,
                distanceUnit = distanceUnit,
                text = text,
                onOpenHike = onOpenHike,
                onOpenWalk = onOpenWalk,
                lines = lines
            )
        }
    }
}

@Composable
private fun HistoryMonthHeader(month: LibraryHistoryMonthSection, text: LibraryHistoryText) {
    val title = remember(month.yearMonth, text) { text.monthTitle(month.yearMonth) }
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .padding(start = HistoryHeaderInset, end = HistoryHeaderInset, top = HistoryHeaderTopPadding)
            .semantics { heading() }
            .testTag(OpenHikesTestTags.libraryHistoryMonth(month.key))
    )
}

@Suppress("LongParameterList")
@Composable
private fun HistoryRow(
    row: LibraryHistoryRowState,
    distanceUnit: DistanceUnit,
    text: LibraryHistoryText,
    onOpenHike: (HikeId) -> Unit,
    onOpenWalk: (HikeId, String) -> Unit,
    lines: HikeLineLookup<HikeId>
) {
    val hikedTemplate = stringResource(R.string.hikes_history_row_hiked)
    val outing = remember(row.key, row.figures, distanceUnit, text, hikedTemplate) {
        HikeRowOuting(
            key = row.key,
            subtitle = text.subtitle(row.figures, distanceUnit),
            spokenSubtitle = text.spokenSubtitle(row.figures, distanceUnit) { percent ->
                String.format(text.locale, hikedTemplate, percent)
            },
            coveredFraction = row.figures.coveredPercent?.let { it / PERCENT_SCALE },
            coveredLabel = row.figures.coveredPercent?.let { text.ringLabel(it) }
        )
    }
    HikeRow(
        hike = row.hike,
        distanceUnit = distanceUnit,
        isSelected = false,
        onClick = {
            val walkId = row.walkId
            if (walkId != null) onOpenWalk(row.hike.id, walkId) else onOpenHike(row.hike.id)
        },
        lines = lines,
        outing = outing
    )
}

@Composable
private fun HistoryLoading() {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = HistoryLoadingPadding)
    ) {
        CircularProgressIndicator(modifier = Modifier.testTag(OpenHikesTestTags.LIBRARY_HISTORY_LOADING))
    }
}

/** A library in which nothing counts as hiked yet, in Totals' own words for what does. */
@Composable
private fun HistoryEmptyCard() {
    HistoryNoticeCard(
        icon = OpenHikesIcons.History,
        iconTint = MaterialTheme.colorScheme.primary,
        title = stringResource(R.string.hikes_history_empty_title),
        body = stringResource(R.string.library_totals_footnote_counting),
        modifier = Modifier
            .semantics(mergeDescendants = true) {}
            .testTag(OpenHikesTestTags.LIBRARY_HISTORY_EMPTY)
    )
}

/** A read that failed, which is not an empty history. */
@Composable
private fun HistoryFailedCard(onRetry: () -> Unit) {
    HistoryNoticeCard(
        icon = OpenHikesIcons.Warning,
        iconTint = MaterialTheme.colorScheme.error,
        title = stringResource(R.string.hikes_history_error_title),
        body = stringResource(R.string.library_totals_error_body),
        modifier = Modifier.testTag(OpenHikesTestTags.LIBRARY_HISTORY_ERROR)
    ) {
        FilledTonalButton(
            onClick = onRetry,
            modifier = Modifier.testTag(OpenHikesTestTags.LIBRARY_HISTORY_RETRY)
        ) {
            Text(text = stringResource(R.string.library_totals_retry))
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun HistoryNoticeCard(
    @DrawableRes icon: Int,
    iconTint: Color,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    action: @Composable () -> Unit = {}
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(HistoryCardCornerRadius),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(HistoryCardPadding),
            verticalArrangement = Arrangement.spacedBy(HistoryCardGap)
        ) {
            Icon(
                painter = painterResource(icon),
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(HistoryCardIconSize)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            action()
        }
    }
}

private const val PERCENT_SCALE = 100.0

private const val HISTORY_LOADING_ITEM_KEY = "loading"
private const val HISTORY_FAILED_ITEM_KEY = "failed"
private const val HISTORY_UNAVAILABLE_ITEM_KEY = "unavailable"

/** The list's key for the notice of a library with nothing hiked yet. */
internal const val HISTORY_EMPTY_ITEM_KEY = "empty"

/** The list's key for the hike under way, pinned above the months. */
internal fun historyPinnedItemKey(pinned: LibraryHistoryPinnedHike): String = "pinned:${pinned.hike.id.value}"
