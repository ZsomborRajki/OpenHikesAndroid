package app.openhikes.core.model

import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

/**
 * *History*: every activity the hiker has made, newest first, a month to a section. The library is
 * lines with walks on them, and its list is the lines; this is the same library by the day it was
 * walked.
 *
 * ## What is listed
 *
 * What [LibraryTotals] counts, and nothing else: one entry for each outing
 * [LibraryTotals.outings] returns as of [asOfEpochMillis], so the list is as long as *Totals* says
 * the hiker has activities, and what counts as walked is decided there once, for both screens. An
 * outing is a hike that carries a clock (a recording, or a GPX file with times) or one walk along a
 * saved trail, so three of Totals' rules show here:
 * - A recording is one entry, the hike's, and the walk it wrote of itself is not a second one.
 * - A walk that lay wholly inside the clock of a hike over the same ground is that afternoon's
 *   second copy and is left out, as Totals leaves it out. It is still in its trail's own History.
 * - An outing that begins after [asOfEpochMillis] has not been made yet. [refreshAtEpochMillis]
 *   names the moment the next one begins, when the list stops being true by time alone.
 *
 * ## What an entry says
 *
 * A walk's entry carries the walk's own figures, the ground it covered and its active time, as the
 * summary it opens does. Totals counts less of a walk a clock overlapped in part, and a row that
 * showed that share would disagree with the screen it opens.
 *
 * An entry names its hike by id and carries no title and no color: the list draws both from the
 * hike as it is now, so a rename shows without a read. A hike deleted since the read is left out
 * by [drawing] until the next read, and so is a month that leaves with nothing in it, so no header
 * stands over no rows. The walks table goes with its hike, so a walk listed here always had its
 * trail when it was read.
 *
 * ## Months
 *
 * Cut in [zoneId], the hiker's zone when the history was read, and named by the list in the
 * hiker's language. A row's day is read in the same zone ([LibraryHistoryRowFigures]), so it is
 * always in the month it stands under.
 */
data class LibraryHistory(
    /** Newest first. A month nothing was walked in is not listed, and none is empty. */
    val months: List<Month>,
    val zoneId: ZoneId,
    val asOfEpochMillis: Long,
    /** When the next outing after [asOfEpochMillis] begins, or `null` when none is ahead. */
    val refreshAtEpochMillis: Long?
) {
    /** One activity: a clocked hike, or one walk along a saved trail. */
    data class Entry(
        /** The hike it was, or the trail it was along. */
        val hikeId: HikeId,
        /** When it began: a clocked hike's first stamp, or a walk's start. */
        val startedAtEpochMillis: Long,
        /** How far it went: a clocked hike's distance, or the ground a walk covered. */
        val distanceMeters: Double,
        /** How long it took: a clocked hike's moving time, or a walk's active time. */
        val seconds: Double,
        /** `null` for a clocked hike. */
        val walk: Walk?
    ) {
        /**
         * Names the entry among all the others, stably across reads: a hike is one entry at most,
         * and each of its walks another.
         */
        val key: String
            get() = walk?.let { "walk:${it.id}" } ?: "hike:${hikeId.value}"
    }

    /** What makes an entry a walk along a saved trail. */
    data class Walk(
        /** The stored walk's own id, which opens its summary. */
        val id: String,
        /** How much of the trail it covered, from 0 to 1. */
        val coveredFraction: Double
    )

    /** A month of the hiker's calendar with an activity in it. */
    data class Month(
        val yearMonth: YearMonth,
        /** The month's first moment in the history's zone. */
        val startEpochMillis: Long,
        /** The next month's first moment in the history's zone. */
        val endEpochMillis: Long,
        /** Newest first, and never empty. */
        val entries: List<Entry>
    ) {
        /** Names the month among the list's other items, stably across reads. */
        val key: String
            get() = "month:$yearMonth"
    }

    /** How many activities are listed, which is Totals' count of them. */
    val count: Int
        get() = months.sumOf { it.entries.size }

    /**
     * The months as a list holding [hikeIds] can draw them: every activity whose hike is among
     * them. An activity whose hike has gone since the read is left out until the next one, and so
     * is a month with nothing left in it.
     */
    fun drawing(hikeIds: Set<HikeId>): List<Month> = months.mapNotNull { month ->
        val drawn = month.entries.filter { it.hikeId in hikeIds }
        when {
            drawn.isEmpty() -> null
            drawn.size == month.entries.size -> month
            else -> month.copy(entries = drawn)
        }
    }

    companion object {
        /** The activities made by [asOfEpochMillis], a month to a section in [zoneId]. */
        fun of(
            hikes: List<LibraryHikeFacts>,
            walks: List<LibraryWalkFacts>,
            asOfEpochMillis: Long,
            zoneId: ZoneId
        ): LibraryHistory {
            val walked = HashMap<String, LibraryWalkFacts>(walks.size)
            for (walk in walks) {
                walk.walkId?.let { walked.putIfAbsent(it, walk) }
            }
            val entries = LibraryTotals.outings(hikes = hikes, walks = walks, asOfEpochMillis = asOfEpochMillis)
                .mapNotNull { outing -> entryOf(outing, walked) }
                // Two that began in the same instant keep one order across reads.
                .sortedWith(compareByDescending<Entry> { it.startedAtEpochMillis }.thenByDescending { it.key })
            return LibraryHistory(
                months = monthsOf(entries, zoneId),
                zoneId = zoneId,
                asOfEpochMillis = asOfEpochMillis,
                refreshAtEpochMillis = LibraryTotals.nextStartAfter(hikes, walks, asOfEpochMillis)
            )
        }

        /**
         * [entries], newest first, a month to a section in [zoneId]: sorted, each month's entries
         * lie together, and the sections keep the order they first appear in.
         */
        fun monthsOf(entries: List<Entry>, zoneId: ZoneId): List<Month> = entries
            .groupBy { entry -> YearMonth.from(Instant.ofEpochMilli(entry.startedAtEpochMillis).atZone(zoneId)) }
            .map { (month, monthEntries) ->
                Month(
                    yearMonth = month,
                    startEpochMillis = month.atDay(1).atStartOfDay(zoneId).toInstant().toEpochMilli(),
                    endEpochMillis = month.plusMonths(1).atDay(1).atStartOfDay(zoneId).toInstant().toEpochMilli(),
                    entries = monthEntries
                )
            }

        /**
         * The entry [outing] is, or `null` for a walk whose stored walk is unknown, which nothing
         * could open.
         */
        private fun entryOf(outing: LibraryOuting, walked: Map<String, LibraryWalkFacts>): Entry? {
            val id = outing.walkId
            val walk = id?.let { walked[it] }
            return when {
                !outing.isWalk -> Entry(
                    hikeId = outing.hikeId,
                    startedAtEpochMillis = outing.dateEpochMillis,
                    distanceMeters = outing.distanceMeters,
                    seconds = outing.movingSeconds,
                    walk = null
                )
                id == null || walk == null -> null
                else -> Entry(
                    hikeId = outing.hikeId,
                    startedAtEpochMillis = outing.dateEpochMillis,
                    distanceMeters = walk.coveredMeters,
                    seconds = walk.activeSeconds,
                    walk = Walk(id = id, coveredFraction = walk.coveredFraction)
                )
            }
        }
    }
}
