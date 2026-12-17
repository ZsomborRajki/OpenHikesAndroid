package app.openhikes.core.common

import app.openhikes.core.model.RouteShape
import app.openhikes.core.testing.EnglishRecordingTitleWords
import com.google.common.truth.Truth.assertThat
import java.text.BreakIterator
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Test

class RecordingTitleTownTest {
    private val sampleDateMillis = 1_781_510_400_000L // June 15, 2026
    private val day = RecordingTitle.day(sampleDateMillis, zoneId = ZoneOffset.UTC, locale = Locale.US)

    private fun title(
        city: String?,
        trail: String?,
        shape: RouteShape? = null,
        words: RecordingTitleWords = EnglishRecordingTitleWords
    ): String? = RecordingTitle.title(
        city = city,
        trail = trail,
        shape = shape,
        startedAtEpochMillis = sampleDateMillis,
        words = words,
        zoneId = ZoneOffset.UTC,
        locale = Locale.US
    )

    @Test
    fun aWalkNoTrailNamedIsNamedForItsTownAndDay() {
        assertThat(title(city = "Bad Reichenhall", trail = null, shape = RouteShape.LOOP))
            .isEqualTo("Bad Reichenhall – $day")
    }

    @Test
    fun aTrailThatSaysItsTownSaysItOnce() {
        assertThat(title(city = "Bad Reichenhall", trail = "Bad Reichenhall Soleweg", shape = RouteShape.LOOP))
            .isEqualTo("Bad Reichenhall Soleweg Loop – $day")
        // Inside another word is not saying it.
        assertThat(title(city = "Au", trail = "Aurach Trail")).isEqualTo("Au – Aurach Trail – $day")
    }

    @Test
    fun withoutATownOrTrailThereIsNothingToSayBeyondTheTimeOfDay() {
        assertThat(title(city = "   ", trail = null)).isNull()
        assertThat(title(city = null, trail = null)).isNull()
    }

    @Test
    fun everyPartComesFromTheLanguagesOwnPatterns() {
        val german = object : RecordingTitleWords {
            override fun timeOfDay(timeOfDay: RecordingTimeOfDay, day: String) = "Morgenwanderung – $day"

            override fun placeAndDay(place: String, day: String) = "$day: $place"

            override fun townTrailAndDay(town: String, trail: String, day: String) = "$day: $town, $trail"

            override fun loop(trail: String) = "Rundweg $trail"
        }
        val named = title(city = "Schönau am Königssee", trail = "Malerwinkel", shape = RouteShape.LOOP, words = german)
        assertThat(named)
            .isEqualTo("$day: Schönau am Königssee, Rundweg Malerwinkel")
        assertThat(title(city = "Schönau am Königssee", trail = null, words = german))
            .isEqualTo("$day: Schönau am Königssee")
        assertThat(RecordingTitle.defaultTitle(sampleDateMillis, german, ZoneOffset.UTC, Locale.US))
            .isEqualTo("Morgenwanderung – $day")
    }

    @Test
    fun aLongTownGivesUpItsEndButNeverTheTrailLoopOrDay() {
        val longTown = "Llanfairpwllgwyngyllgogerychwyrndrobwllllantysiliogogogoch ".repeat(4).trim()
        val named = title(city = longTown, trail = "Coastal Path", shape = RouteShape.LOOP)!!
        assertThat(named).endsWith(" – Coastal Path Loop – $day")
        assertThat(named).startsWith("Llanfairpwll")
        assertBounded(named)

        val townOnly = title(city = longTown, trail = null)!!
        assertThat(townOnly).endsWith(" – $day")
        assertBounded(townOnly)
    }

    @Test
    fun rightToLeftAndNonLatinTownsAreCutOnWholeCharacters() {
        val towns = listOf(
            "القدس".repeat(40),
            "תל אביב–יפו ".repeat(20),
            "हिमाचल प्रदेश ".repeat(20),
            "東京都八王子市".repeat(30),
            "🇨🇭👨‍👩‍👧".repeat(70)
        )
        for (town in towns) {
            for (trail in listOf(null, "Ridge Trail", "Ρ".repeat(200))) {
                val named = title(city = town, trail = trail, shape = RouteShape.LOOP)!!
                assertThat(named).endsWith(" – $day")
                assertBounded(named)
                val graphemes = graphemesOf(named)
                // Every cluster of the result is one the town, the trail or the words had whole.
                val source = graphemesOf(town) + graphemesOf(trail.orEmpty()) + graphemesOf(" – Loop – $day")
                assertThat(source).containsAtLeastElementsIn(graphemes.toSet())
            }
        }
    }

    private fun assertBounded(title: String) {
        assertThat(title.toByteArray(Charsets.UTF_8).size).isAtMost(HikeTitle.MAXIMUM_UTF8_BYTES)
        assertThat(graphemesOf(title).size).isAtMost(HikeTitle.MAXIMUM_CHARACTERS)
        assertThat(HikeTitle.bounded(title)).isEqualTo(title)
    }

    private fun graphemesOf(text: String): List<String> {
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(text)
        val clusters = ArrayList<String>()
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            clusters.add(text.substring(start, end))
            start = end
            end = iterator.next()
        }
        return clusters
    }
}
