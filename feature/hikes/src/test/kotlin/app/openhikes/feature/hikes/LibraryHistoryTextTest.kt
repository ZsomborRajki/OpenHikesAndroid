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

        assertThat(LibraryHistoryText(Locale.US).monthTitle(december)).isEqualTo("December 2026")
        assertThat(LibraryHistoryText(Locale.GERMANY).monthTitle(december)).isEqualTo("Dezember 2026")
        // Polish and Russian write a month small, and a header opens with a capital all the same.
        assertThat(LibraryHistoryText(Locale.forLanguageTag("pl-PL")).monthTitle(december))
            .startsWith("Grudzień")
        assertThat(LibraryHistoryText(Locale.forLanguageTag("ru-RU")).monthTitle(december))
            .startsWith("Декабрь")
    }

    @Test
    fun aRowSaysItsDayDistanceAndTimeAndAnActivityWithNoTimeSaysNone() {
        assertThat(LibraryHistoryText(Locale.US).subtitle(walk, DistanceUnit.METRIC))
            .isEqualTo("Sat, Dec 12 · 8.2 km · 2h 10m")
        assertThat(LibraryHistoryText(Locale.US).subtitle(walk.copy(seconds = null), DistanceUnit.METRIC))
            .isEqualTo("Sat, Dec 12 · 8.2 km")
        assertThat(LibraryHistoryText(Locale.US).subtitle(walk, DistanceUnit.IMPERIAL))
            .startsWith("Sat, Dec 12 · 5.1 mi")
        // The day in the language's own order and words.
        assertThat(LibraryHistoryText(Locale.GERMANY).subtitle(walk, DistanceUnit.METRIC))
            .startsWith("Sa., 12. Dez.")
    }

    @Test
    fun theSpokenRowSaysTheWholeDateInWordsAndHowMuchOfItsTrailAWalkCovered() {
        val spoken = LibraryHistoryText(Locale.US).spokenSubtitle(walk, DistanceUnit.METRIC) { "$it hiked" }

        assertThat(spoken).isEqualTo("Saturday, December 12, 2026, 8.2 kilometers, 2 hours 10 minutes, 46% hiked")
        val recording = walk.copy(coveredPercent = null)
        assertThat(LibraryHistoryText(Locale.US).spokenSubtitle(recording, DistanceUnit.METRIC) { "$it hiked" })
            .isEqualTo("Saturday, December 12, 2026, 8.2 kilometers, 2 hours 10 minutes")
    }

    @Test
    fun theRingHoldsTheWholePercentWithoutItsSign() {
        assertThat(LibraryHistoryText(Locale.US).ringLabel(46)).isEqualTo("46")
        assertThat(LibraryHistoryText(Locale.US).ringLabel(100)).isEqualTo("100")
    }
}
