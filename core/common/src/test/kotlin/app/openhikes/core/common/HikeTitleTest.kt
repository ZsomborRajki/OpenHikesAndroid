package app.openhikes.core.common

import app.openhikes.core.testing.EnglishHikeTitleWords as English
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HikeTitleTest {
    @Test
    fun importedPrefersTrackNameFallsBackToFileStemAndCapsLongNames() {
        assertThat(HikeTitle.imported("  Alpine   Ridge ", "ignored.gpx")).isEqualTo("Alpine   Ridge")
        assertThat(HikeTitle.imported("   ", "/storage/emulated/0/Download/Thumsee Loop.gpx"))
            .isEqualTo("Thumsee Loop")
        assertThat(HikeTitle.imported(null, ".gpx")).isEmpty()

        val hugeFileName = "T".repeat(160) + ".gpx"
        assertThat(HikeTitle.imported(null, hugeFileName)).hasLength(128)
    }

    @Test
    fun importedTrackOfSeveralFallsBackToFileStemAndItsPlaceInTheFile() {
        assertThat(HikeTitle.imported("Day 1", "alps-week.gpx", trackNumber = 1, words = English)).isEqualTo("Day 1")
        assertThat(HikeTitle.imported(" ", "Download/alps-week.gpx", trackNumber = 2, words = English))
            .isEqualTo("alps-week, Track 2")
        assertThat(HikeTitle.imported(null, null, trackNumber = 3, words = English)).isEqualTo("Track 3")

        val hugeFileName = "T".repeat(160) + ".gpx"
        assertThat(HikeTitle.imported(null, hugeFileName, trackNumber = 4, words = English)).hasLength(128)
    }

    @Test
    fun aLongFileStemGivesWayToTheTrackNumberSoUnnamedTracksStayApart() {
        val longStem = "T".repeat(128) + ".gpx"
        val first = HikeTitle.imported(null, longStem, trackNumber = 1, words = English)
        val twelfth = HikeTitle.imported(null, longStem, trackNumber = 12, words = English)

        assertThat(first).endsWith(", Track 1")
        assertThat(twelfth).endsWith(", Track 12")
        assertThat(first).hasLength(HikeTitle.MAXIMUM_CHARACTERS)
        assertThat(twelfth).hasLength(HikeTitle.MAXIMUM_CHARACTERS)

        // Four-byte emoji spend the byte budget before the grapheme one: the suffix still fits.
        val emojiStem = "🏔".repeat(128) + ".gpx"
        val emojiTitle = HikeTitle.imported(null, emojiStem, trackNumber = 3, words = English)
        assertThat(emojiTitle).endsWith(", Track 3")
        assertThat(emojiTitle.toByteArray(Charsets.UTF_8).size).isAtMost(HikeTitle.MAXIMUM_UTF8_BYTES)
        assertThat(emojiTitle.codePointCount(0, emojiTitle.length)).isAtMost(HikeTitle.MAXIMUM_CHARACTERS)
    }

    @Test
    fun titleEditDistinguishesUnchangedRenamedAndClearedDrafts() {
        assertThat(HikeTitleEdit.of("  Thumsee Loop ", "Thumsee Loop"))
            .isEqualTo(HikeTitleEdit.Unchanged)
        assertThat(HikeTitleEdit.of("Evening Walk", "Thumsee Loop"))
            .isEqualTo(HikeTitleEdit.Renamed("Evening Walk"))
        assertThat(HikeTitleEdit.of("   ", "Custom Title"))
            .isEqualTo(HikeTitleEdit.Renamed(null))
    }
}
