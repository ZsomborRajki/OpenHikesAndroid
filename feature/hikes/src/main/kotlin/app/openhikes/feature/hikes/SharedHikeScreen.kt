package app.openhikes.feature.hikes

import android.text.BidiFormatter
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.WordsLocale
import app.openhikes.core.ui.components.LibraryUnavailableNotice
import app.openhikes.core.ui.components.SheetHeader
import app.openhikes.core.ui.components.SheetHeaderNavigation
import app.openhikes.core.ui.components.TrailPlaceRowContent
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

private val ScreenHorizontalPadding = 16.dp
private val SectionSpacing = 16.dp
private val CardCorner = 24.dp
private val ButtonProgressSize = 20.dp
private val PlaceRowMinHeight = 52.dp
private val PlaceRowPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)

/**
 * Stateful Navigation 3 entry composable for a hike opened from an `openhikes.app` link.
 * [onOpenSavedHike] opens the hike's copy in My Hikes, once the hiker added it or had before.
 */
@Composable
fun SharedHikeRoute(
    linkId: String,
    onClose: () -> Unit,
    onOpenSavedHike: (HikeId) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SharedHikeViewModel =
        hiltViewModel<SharedHikeViewModel, SharedHikeViewModel.Factory>(key = "shared-hike-$linkId") { factory ->
            factory.create(linkId)
        }
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val currentOnOpenSavedHike by rememberUpdatedState(onOpenSavedHike)
    LaunchedEffect(uiState.pendingOpenHikeId) {
        val hikeId = uiState.pendingOpenHikeId ?: return@LaunchedEffect
        viewModel.onConsumePendingOpenHike()
        currentOnOpenSavedHike(hikeId)
    }
    SharedHikeScreen(
        uiState = uiState,
        onClose = onClose,
        onTryAgain = viewModel::onTryAgain,
        onAddOrOpen = viewModel::onAddOrOpen,
        modifier = modifier
    )
}

/**
 * Stateless shared hike sheet: the hike's title, day and figures with *Add to My Hikes*, its notes
 * and its places, or what kept it from showing. Every text that came with the link is shown as plain text.
 */
@Composable
fun SharedHikeScreen(
    uiState: SharedHikeUiState,
    onClose: () -> Unit,
    onTryAgain: () -> Unit,
    onAddOrOpen: () -> Unit,
    modifier: Modifier = Modifier
) {
    val summary = uiState.summary
    Column(modifier = modifier.fillMaxSize()) {
        SheetHeader(
            title = summary?.title?.ifBlank { null } ?: stringResource(R.string.shared_hike_heading),
            navigation = SheetHeaderNavigation.CLOSE,
            onNavigate = onClose,
            navigationTestTag = OpenHikesTestTags.SHARED_HIKE_CLOSE,
            titleTestTag = OpenHikesTestTags.SHARED_HIKE_TITLE
        )
        LazyColumn(
            contentPadding = PaddingValues(
                start = ScreenHorizontalPadding,
                top = 8.dp,
                end = ScreenHorizontalPadding,
                bottom = 40.dp
            ),
            modifier = Modifier.fillMaxSize()
        ) {
            item(key = "hike") {
                when (val phase = uiState.phase) {
                    SharedHikePhase.Loading -> SharedHikeLoadingCard()
                    is SharedHikePhase.Failed -> SharedHikeProblemCard(
                        problem = phase.problem,
                        onTryAgain = onTryAgain
                    )
                    is SharedHikePhase.Loaded -> SharedHikeDetails(
                        summary = phase.summary,
                        distanceUnit = uiState.distanceUnit
                    )
                }
            }
            item(key = "add") { SharedHikeAddSection(uiState = uiState, onAddOrOpen = onAddOrOpen) }
            summary?.notes?.let { notes -> item(key = "notes") { SharedHikeNotesCard(notes = notes) } }
            sharedHikePlaces(places = summary?.places.orEmpty(), distanceUnit = uiState.distanceUnit)
        }
    }
}

@Composable
private fun SharedHikeDetails(summary: SharedHikeSummary, distanceUnit: DistanceUnit) {
    Column(verticalArrangement = Arrangement.spacedBy(SectionSpacing)) {
        SharedHikeByline(summary)
        HeadlineStatsStrip(sharedHikeStats(summary, distanceUnit))
    }
}

@Composable
private fun SharedHikeByline(summary: SharedHikeSummary) {
    val locale = LocalConfiguration.current.locales[0]
    val dateText = remember(summary.day, locale) { formatSharedDay(summary.day, locale) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = dateText,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag(OpenHikesTestTags.SHARED_HIKE_DATE)
        )
        summary.sharedBy?.let { sender ->
            // Isolated, so a name written right to left keeps its own order inside the sentence.
            val isolatedSender = remember(sender) { BidiFormatter.getInstance().unicodeWrap(sender) }
            Text(
                text = stringResource(R.string.shared_hike_shared_by, isolatedSender),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(OpenHikesTestTags.SHARED_HIKE_SHARED_BY)
            )
        }
    }
}

@Composable
private fun sharedHikeStats(summary: SharedHikeSummary, distanceUnit: DistanceUnit): List<HeadlineStat> = buildList {
    add(
        HeadlineStat(
            label = stringResource(R.string.hike_detail_stat_distance),
            value = HikeMetricsFormatter.formatDistance(summary.distanceMeters, distanceUnit),
            testTag = OpenHikesTestTags.SHARED_HIKE_DISTANCE
        )
    )
    summary.ascentMeters?.let { ascent ->
        add(
            HeadlineStat(
                label = stringResource(R.string.hike_detail_stat_gain),
                value = HikeMetricsFormatter.formatElevation(ascent, distanceUnit),
                testTag = OpenHikesTestTags.SHARED_HIKE_CLIMB
            )
        )
    }
    summary.durationSeconds?.let { seconds ->
        add(
            HeadlineStat(
                label = stringResource(R.string.hike_detail_stat_duration),
                value = HikeMetricsFormatter.formatDuration(seconds),
                testTag = OpenHikesTestTags.SHARED_HIKE_DURATION
            )
        )
    }
    summary.estimatedSeconds?.let { seconds ->
        add(
            HeadlineStat(
                label = stringResource(R.string.shared_hike_stat_estimated_time),
                value = HikeMetricsFormatter.formatDuration(seconds),
                testTag = OpenHikesTestTags.SHARED_HIKE_ESTIMATED_TIME
            )
        )
    }
}

/** The day as the sender's document gives it: a calendar day with no time and no zone. */
internal fun formatSharedDay(day: LocalDate, locale: Locale): String =
    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
        .withLocale(WordsLocale.of(locale))
        .format(day)

@Composable
private fun SharedHikeAddSection(uiState: SharedHikeUiState, onAddOrOpen: () -> Unit) {
    val isSaved = uiState.savedCopyId != null
    // Until the library was tried, nothing here is known: neither what to offer nor what to say of it.
    if (!isSaved && (uiState.summary == null || uiState.library == null)) return
    val isLibraryUnavailable = uiState.library == LibraryStorageState.TEMPORARY
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(top = SectionSpacing)
    ) {
        if (isSaved) {
            FilledTonalButton(
                onClick = onAddOrOpen,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(OpenHikesTestTags.SHARED_HIKE_OPEN_SAVED)
            ) {
                Text(text = stringResource(R.string.shared_hike_open_saved))
            }
            Text(
                text = stringResource(R.string.shared_hike_already_saved),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            SharedHikeAddButton(
                isAdding = uiState.isAdding,
                enabled = !isLibraryUnavailable,
                onAdd = onAddOrOpen
            )
            if (isLibraryUnavailable) {
                LibraryUnavailableNotice()
            } else if (uiState.addFailed) {
                Text(
                    text = stringResource(R.string.shared_hike_add_failed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag(OpenHikesTestTags.SHARED_HIKE_ADD_FAILED)
                )
            } else {
                Text(
                    text = stringResource(R.string.shared_hike_not_saved),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SharedHikeAddButton(isAdding: Boolean, enabled: Boolean, onAdd: () -> Unit) {
    val addingDescription = stringResource(R.string.shared_hike_adding)
    Button(
        onClick = onAdd,
        enabled = enabled && !isAdding,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (isAdding) Modifier.semantics { contentDescription = addingDescription } else Modifier)
            .testTag(OpenHikesTestTags.SHARED_HIKE_ADD)
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isAdding) {
                CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(ButtonProgressSize)
                )
            }
            Text(text = stringResource(R.string.shared_hike_add))
        }
    }
}

@Composable
private fun SharedHikeLoadingCard() {
    val loading = stringResource(R.string.shared_hike_loading)
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(CardCorner),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp)
                .semantics(mergeDescendants = true) {}
                .testTag(OpenHikesTestTags.SHARED_HIKE_LOADING)
        ) {
            CircularProgressIndicator()
            Text(
                text = loading,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun SharedHikeProblemCard(problem: SharedHikeProblem, onTryAgain: () -> Unit) {
    val words = problem.words()
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(CardCorner),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp)
        ) {
            Icon(
                painter = painterResource(words.icon),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = stringResource(words.title),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .semantics {
                        heading()
                        liveRegion = LiveRegionMode.Polite
                    }
                    .testTag(OpenHikesTestTags.sharedHikeProblem(problem.name.lowercase(Locale.ROOT)))
            )
            Text(
                text = stringResource(words.body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            if (problem.canTryAgain) {
                FilledTonalButton(
                    onClick = onTryAgain,
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .testTag(OpenHikesTestTags.SHARED_HIKE_TRY_AGAIN)
                ) {
                    Text(text = stringResource(R.string.shared_hike_try_again))
                }
            }
        }
    }
}

private class ProblemWords(val icon: Int, @StringRes val title: Int, @StringRes val body: Int)

private fun SharedHikeProblem.words(): ProblemWords = when (this) {
    SharedHikeProblem.OFFLINE -> ProblemWords(
        OpenHikesIcons.CloudOff,
        R.string.shared_hike_offline_title,
        R.string.shared_hike_offline_body
    )
    SharedHikeProblem.DATA_SAVER -> ProblemWords(
        OpenHikesIcons.CloudOff,
        R.string.shared_hike_data_saver_title,
        R.string.shared_hike_data_saver_body
    )
    SharedHikeProblem.NOT_FOUND -> ProblemWords(
        OpenHikesIcons.Warning,
        R.string.shared_hike_not_found_title,
        R.string.shared_hike_not_found_body
    )
    SharedHikeProblem.NEWER_VERSION -> ProblemWords(
        OpenHikesIcons.Warning,
        R.string.shared_hike_newer_title,
        R.string.shared_hike_newer_body
    )
    SharedHikeProblem.UNREADABLE -> ProblemWords(
        OpenHikesIcons.Warning,
        R.string.shared_hike_unreadable_title,
        R.string.shared_hike_unreadable_body
    )
    SharedHikeProblem.UNAVAILABLE -> ProblemWords(
        OpenHikesIcons.CloudOff,
        R.string.shared_hike_unavailable_title,
        R.string.shared_hike_unavailable_body
    )
}

@Composable
private fun SharedHikeNotesCard(notes: String) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = SectionSpacing)
    ) {
        SharedHikeSectionHeading(stringResource(R.string.shared_hike_notes_heading))
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(CardCorner),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = notes,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .padding(16.dp)
                    .testTag(OpenHikesTestTags.SHARED_HIKE_NOTES)
            )
        }
    }
}

/** Each place is an item of its own, as a link can hold 500; side by side they read as one card. */
private fun LazyListScope.sharedHikePlaces(places: List<TrailPlaceRow>, distanceUnit: DistanceUnit) {
    if (places.isEmpty()) return
    item(key = "places") {
        SharedHikeSectionHeading(
            text = stringResource(R.string.hike_detail_section_places),
            modifier = Modifier.padding(top = SectionSpacing, bottom = 8.dp)
        )
    }
    itemsIndexed(
        items = places,
        key = { _, row -> "place-${row.id}" },
        contentType = { _, _ -> "place" }
    ) { index, row ->
        SharedHikePlaceRow(
            row = row,
            distanceUnit = distanceUnit,
            isFirst = index == 0,
            isLast = index == places.lastIndex
        )
    }
}

/** The sender's note shows whole: until the hike is added there is no other page to read it on. */
@Composable
private fun SharedHikePlaceRow(row: TrailPlaceRow, distanceUnit: DistanceUnit, isFirst: Boolean, isLast: Boolean) {
    val top = if (isFirst) CardCorner else 0.dp
    val bottom = if (isLast) CardCorner else 0.dp
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            if (!isFirst) {
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }
            TrailPlaceRowContent(
                row = row,
                distanceUnit = distanceUnit,
                noteMaxLines = Int.MAX_VALUE,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = PlaceRowMinHeight)
                    .semantics(mergeDescendants = true) {}
                    .testTag(OpenHikesTestTags.SHARED_HIKE_PLACE)
                    .padding(PlaceRowPadding)
            )
        }
    }
}

@Composable
private fun SharedHikeSectionHeading(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier
            .padding(horizontal = 4.dp)
            .semantics { heading() }
    )
}
