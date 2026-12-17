package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WalkShareFigureTextTest {
    private fun split(value: String) = WalkShareFigureText.runs(value).map { it.text to it.isNumber }

    @Test
    fun aNumberKeepsItsMarksAndItsUnitKeepsItsSpace() {
        assertThat(split("11 km")).containsExactly("11" to true, " km" to false).inOrder()
        assertThat(split("2.8 km/h")).containsExactly("2.8" to true, " km/h" to false).inOrder()
        assertThat(split("12,5 km")).containsExactly("12,5" to true, " km" to false).inOrder()
        assertThat(split("1,234 ft")).containsExactly("1,234" to true, " ft" to false).inOrder()
        // A grouping space, as French and Russian write a thousand, stays with the number.
        assertThat(split("1 234 m")).containsExactly("1 234" to true, " m" to false).inOrder()
        assertThat(split("62%")).containsExactly("62" to true, "%" to false).inOrder()
    }

    @Test
    fun aDurationAlternatesNumbersAndUnits() {
        assertThat(split("3h 50m"))
            .containsExactly("3" to true, "h " to false, "50" to true, "m" to false)
            .inOrder()
        assertThat(split("1:05")).containsExactly("1:05" to true)
    }

    @Test
    fun theRunsJoinedGiveTheTextBack() {
        for (value in listOf("", "km", "11 km", "3 h 50 min", "%62", "1.234,5 m")) {
            assertThat(WalkShareFigureText.runs(value).joinToString("") { it.text }).isEqualTo(value)
        }
        assertThat(WalkShareFigureText.runs("")).isEmpty()
    }
}
