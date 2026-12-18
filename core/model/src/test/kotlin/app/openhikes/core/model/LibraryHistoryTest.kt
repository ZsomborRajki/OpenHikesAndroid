package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.Test

/** What the library's History lists, and in which order: what Totals counts, newest first. */
class LibraryHistoryTest {
    private val utc = ZoneOffset.UTC
    private val alps = LibraryFootprint(47.55, 47.60, 12.95, 0.05)
    private val zurich = LibraryFootprint(47.36, 47.40, 8.50, 0.05)
    private val asOf = millis(2026, 12, 18, 12)

    private fun millis(year: Int, month: Int, day: Int, hour: Int = 9): Long =
        ZonedDateTime.of(year, month, day, hour, 0, 0, 0, utc).toInstant().toEpochMilli()

    private fun clocked(
        id: String,
        startEpochMillis: Long,
        meters: Double = 8_000.0,
        movingSeconds: Double = 7_200.0,
        isFromCommunity: Boolean = false,
        footprint: LibraryFootprint? = alps
    ) = LibraryHikeFacts(
        hikeId = HikeId(id),
        title = id,
        dateEpochMillis = startEpochMillis,
        distanceMeters = meters,
        climbMeters = 300.0,
        highestMeters = 1_200.0,
        movingSeconds = movingSeconds,
        clockStartEpochMillis = startEpochMillis,
        clockEndEpochMillis = startEpochMillis + 3 * 3_600_000L,
        isFromCommunity = isFromCommunity,
        footprint = footprint
    )

    private fun trail(id: String) = LibraryHikeFacts(
        hikeId = HikeId(id),
        title = id,
        dateEpochMillis = millis(2025, 1, 1),
        distanceMeters = 10_000.0,
        climbMeters = 400.0,
        highestMeters = 1_500.0,
        movingSeconds = null,
        clockStartEpochMillis = null,
        clockEndEpochMillis = null
    )

    @Suppress("LongParameterList")
    private fun walk(
        trailId: String,
        walkId: String?,
        startEpochMillis: Long,
        covered: Double = 4_000.0,
        activeSeconds: Double = 3_600.0,
        coveredFraction: Double = 0.4,
        isRecordingsOwn: Boolean = false,
        footprint: LibraryFootprint? = alps
    ) = LibraryWalkFacts(
        hikeId = HikeId(trailId),
        startedAtEpochMillis = startEpochMillis,
        endedAtEpochMillis = startEpochMillis + 2 * 3_600_000L,
        coveredMeters = covered,
        walkedMeters = covered,
        activeSeconds = activeSeconds,
        climbMeters = 100.0,
        isRecordingsOwn = isRecordingsOwn,
        trailHasChanged = false,
        footprint = footprint,
        walkId = walkId,
        coveredFraction = coveredFraction
    )

    private fun history(hikes: List<LibraryHikeFacts>, walks: List<LibraryWalkFacts> = emptyList()) =
        LibraryHistory.of(hikes = hikes, walks = walks, asOfEpochMillis = asOf, zoneId = utc)

    private fun LibraryHistory.keys(): List<String> = months.flatMap { month -> month.entries.map { it.key } }

    @Test
    fun listsExactlyWhatTotalsCountsNewestFirst() {
        val hikes = listOf(
            clocked("recording", millis(2026, 12, 2)),
            clocked("timed-file", millis(2026, 10, 5)),
            clocked("community-copy", millis(2026, 11, 1), isFromCommunity = true),
            trail("drawn")
        )
        val walks = listOf(
            walk("drawn", "walk-a", millis(2026, 11, 20)),
            walk("drawn", "walk-b", millis(2026, 12, 10))
        )

        val history = history(hikes, walks)

        assertThat(history.keys()).containsExactly(
            "walk:walk-b",
            "hike:recording",
            "walk:walk-a",
            "hike:timed-file"
        ).inOrder()
        val totals = LibraryTotals.compute(hikes = hikes, walks = walks, asOfEpochMillis = asOf, zoneId = utc)
        assertThat(history.count).isEqualTo(totals.allTime.outings)
    }

    @Test
    fun aRecordingIsOneRowAndTheWalkItWroteOfItselfIsNone() {
        val start = millis(2026, 12, 2)
        val history = history(
            hikes = listOf(clocked("recording", start)),
            walks = listOf(walk("recording", "own-walk", start, isRecordingsOwn = true))
        )

        assertThat(history.keys()).containsExactly("hike:recording")
    }

    @Test
    fun aWalkWhollyInsideARecordingOverTheSameGroundIsLeftOutButOneElsewhereIsListed() {
        val start = millis(2026, 12, 2)
        val history = history(
            hikes = listOf(clocked("recording", start, footprint = alps), trail("saved")),
            walks = listOf(
                walk("saved", "same-ground", start + 1_800_000L, footprint = alps),
                walk("saved", "elsewhere", start + 1_800_000L, footprint = zurich)
            )
        )

        assertThat(history.keys()).containsExactly("hike:recording", "walk:elsewhere")
    }

    @Test
    fun anOutingThatBeginsLaterIsNotListedYetAndNamesWhenTheListChanges() {
        val ahead = asOf + 3_600_000L
        val history = history(
            hikes = listOf(clocked("past", millis(2026, 12, 1)), clocked("ahead", ahead))
        )

        assertThat(history.keys()).containsExactly("hike:past")
        assertThat(history.refreshAtEpochMillis).isEqualTo(ahead)
        assertThat(history.asOfEpochMillis).isEqualTo(asOf)
    }

    @Test
    fun aWalkCarriesItsOwnFiguresEvenWhenAClockTookPartOfIt() {
        val recordingStart = millis(2026, 12, 2, hour = 9)
        // Begins an hour into a three-hour recording and runs two hours: Totals keeps a share.
        val walkStart = recordingStart + 2 * 3_600_000L
        val history = history(
            hikes = listOf(clocked("recording", recordingStart), trail("saved")),
            walks = listOf(
                walk("saved", "partly", walkStart, covered = 5_000.0, activeSeconds = 6_000.0, coveredFraction = 0.5)
            )
        )

        val entry = history.months.single().entries.first { it.walk != null }
        assertThat(entry.distanceMeters).isEqualTo(5_000.0)
        assertThat(entry.seconds).isEqualTo(6_000.0)
        assertThat(entry.walk).isEqualTo(LibraryHistory.Walk(id = "partly", coveredFraction = 0.5))
        assertThat(entry.hikeId).isEqualTo(HikeId("saved"))
    }

    @Test
    fun aClockedHikeCarriesItsDistanceAndMovingTime() {
        val history = history(hikes = listOf(clocked("recording", millis(2026, 12, 2), 12_500.0, 9_000.0)))

        val entry = history.months.single().entries.single()
        assertThat(entry.distanceMeters).isEqualTo(12_500.0)
        assertThat(entry.seconds).isEqualTo(9_000.0)
        assertThat(entry.walk).isNull()
    }

    @Test
    fun aWalkNotReadFromAStoredWalkIsNotListedForNothingCouldOpenIt() {
        val history = history(
            hikes = listOf(trail("saved")),
            walks = listOf(walk("saved", walkId = null, startEpochMillis = millis(2026, 12, 2)))
        )

        assertThat(history.months).isEmpty()
    }

    @Test
    fun twoThatBeganInTheSameInstantKeepOneOrderAcrossReads() {
        val start = millis(2026, 12, 3)
        val hikes = listOf(trail("saved"))
        val first = history(hikes, listOf(walk("saved", "a", start, footprint = zurich), walk("saved", "b", start)))
        val second = history(hikes, listOf(walk("saved", "b", start), walk("saved", "a", start, footprint = zurich)))

        assertThat(first.keys()).containsExactly("walk:b", "walk:a").inOrder()
        assertThat(second.keys()).isEqualTo(first.keys())
    }

    @Test
    fun drawingLeavesOutAHikeGoneSinceTheReadAndAMonthLeftEmpty() {
        val history = history(
            hikes = listOf(
                clocked("kept", millis(2026, 12, 2)),
                clocked("gone", millis(2026, 12, 4)),
                clocked("gone-alone", millis(2026, 11, 4))
            )
        )

        val drawn = history.drawing(setOf(HikeId("kept")))

        assertThat(drawn.map { it.key }).containsExactly("month:2026-12")
        assertThat(drawn.single().entries.map { it.key }).containsExactly("hike:kept")
        assertThat(history.drawing(emptySet())).isEmpty()
    }

    @Test
    fun anEmptyLibraryHasNoMonths() {
        val history = history(hikes = listOf(trail("never-walked")))

        assertThat(history.months).isEmpty()
        assertThat(history.count).isEqualTo(0)
        assertThat(history.refreshAtEpochMillis).isNull()
    }
}
