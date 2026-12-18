package app.openhikes.feature.hikes

import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.LibraryHistoryRowFigures
import com.google.common.truth.Truth.assertThat
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LibraryHistoryTextTest {
    private val walk = LibraryHistoryRowFigures(
        day = LocalDate.of(2026, 12, 12),
        distanceMeters = 8_200.0,
        seconds = 7_800.0,
        coveredPercent = 46
    )

    @Test
    fun aMonthIsNamedInTheHikersLanguageOpeningWithACapital() {
        val december = YearMonth.of(2026, 12)

        assertThat(LibraryHistoryText.monthTitle(december, Locale.US)).isEqualTo("December 2026")
        assertThat(LibraryHistoryText.monthTitle(december, Locale.GERMANY)).isEqualTo("Dezember 2026")
        // Polish and Russian write a month small, and a header opens with a capital all the same.
        assertThat(LibraryHistoryText.monthTitle(december, Locale.forLanguageTag("pl-PL")))
            .startsWith("Grudzień")
        assertThat(LibraryHistoryText.monthTitle(december, Locale.forLanguageTag("ru-RU")))
            .startsWith("Декабрь")
    }

    @Test
    fun aRowSaysItsDayDistanceAndTimeAndAnActivityWithNoTimeSaysNone() {
        assertThat(LibraryHistoryText.subtitle(walk, DistanceUnit.METRIC, Locale.US))
            .isEqualTo("Sat, Dec 12 · 8.2 km · 2h 10m")
        assertThat(LibraryHistoryText.subtitle(walk.copy(seconds = null), DistanceUnit.METRIC, Locale.US))
            .isEqualTo("Sat, Dec 12 · 8.2 km")
        assertThat(LibraryHistoryText.subtitle(walk, DistanceUnit.IMPERIAL, Locale.US))
            .startsWith("Sat, Dec 12 · 5.1 mi")
        // The day in the language's own order and words.
        assertThat(LibraryHistoryText.subtitle(walk, DistanceUnit.METRIC, Locale.GERMANY))
            .startsWith("Sa., 12. Dez.")
    }

    @Test
    fun theSpokenRowSaysTheWholeDateInWordsAndHowMuchOfItsTrailAWalkCovered() {
        val spoken = LibraryHistoryText.spokenSubtitle(walk, DistanceUnit.METRIC, Locale.US) { "$it hiked" }

        assertThat(spoken).isEqualTo("Saturday, December 12, 2026, 8.2 kilometers, 2 hours 10 minutes, 46% hiked")
        val recording = walk.copy(coveredPercent = null)
        assertThat(LibraryHistoryText.spokenSubtitle(recording, DistanceUnit.METRIC, Locale.US) { "$it hiked" })
            .isEqualTo("Saturday, December 12, 2026, 8.2 kilometers, 2 hours 10 minutes")
    }

    @Test
    fun theRingHoldsTheWholePercentWithoutItsSign() {
        assertThat(LibraryHistoryText.ringLabel(46, Locale.US)).isEqualTo("46")
        assertThat(LibraryHistoryText.ringLabel(100, Locale.US)).isEqualTo("100")
    }
}
