package app.openhikes.feature.hikes

import androidx.compose.runtime.Immutable
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.LibraryHistoryRowFigures
import java.time.YearMonth

/**
 * The library's *History* switch and, while it is on, what the list under it shows.
 *
 * [content] is only drawn while [isShown]: the list it stands for is read only then.
 */
@Immutable
data class LibraryHistoryUiState(
    val isShown: Boolean = false,
    val content: LibraryHistoryContent = LibraryHistoryContent.Loading
)

/** What the History list shows: a first read under way, a read that failed, or its months. */
@Immutable
sealed interface LibraryHistoryContent {
    data object Loading : LibraryHistoryContent

    /** The library could not be read, which is not an empty history: the list offers Try Again. */
    data object Failed : LibraryHistoryContent

    /** This launch could not open the saved hikes, so it cannot say what has been hiked. */
    data object Unavailable : LibraryHistoryContent

    /** The months that have a row to draw, newest first; none is a library with nothing hiked yet. */
    data class Read(val months: List<LibraryHistoryMonthSection>) : LibraryHistoryContent
}

/** One month of the History, named by [key] (`month:2026-12`) in the list. */
@Immutable
data class LibraryHistoryMonthSection(val key: String, val yearMonth: YearMonth, val rows: List<LibraryHistoryRowState>)

/**
 * One activity: [hike] as it is now names and colors the row, [figures] are the activity's own.
 * [walkId] is the walk the row opens the summary of, or null for a hike's own clocked outing,
 * which opens the hike.
 */
@Immutable
data class LibraryHistoryRowState(
    val key: String,
    val hike: HikeSummary,
    val walkId: String?,
    val figures: LibraryHistoryRowFigures
)
