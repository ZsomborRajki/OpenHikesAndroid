package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class PartitionPointTest {
    @Test
    fun findsTheFirstElementAtOrPastTheTargetAndTheFirstOnePastIt() {
        val distances = listOf(0.0, 10.0, 10.0, 10.0, 25.0)

        assertThat(distances.partitionPoint { it < 10.0 }).isEqualTo(1)
        assertThat(distances.partitionPoint { it <= 10.0 }).isEqualTo(4)
        assertThat(distances.partitionPoint { it < 12.0 }).isEqualTo(4)
        assertThat(distances.partitionPoint { it <= 12.0 }).isEqualTo(4)
    }

    @Test
    fun answersWithTheEndsWhenEveryElementIsOnOneSide() {
        val distances = listOf(1.0, 2.0, 3.0)

        assertThat(distances.partitionPoint { it < 0.5 }).isEqualTo(0)
        assertThat(distances.partitionPoint { it <= 3.0 }).isEqualTo(3)
        assertThat(emptyList<Double>().partitionPoint { it < 1.0 }).isEqualTo(0)
        assertThat(DoubleArray(0).partitionPoint { it < 1.0 }).isEqualTo(0)
    }

    @Test
    fun looksOnlyBetweenTheGivenIndices() {
        val distances = listOf(0.0, 1.0, 2.0, 3.0, 4.0)

        assertThat(distances.partitionPoint(fromIndex = 2, toIndex = 4) { it < 0.0 }).isEqualTo(2)
        assertThat(distances.partitionPoint(fromIndex = 2, toIndex = 4) { it < 3.0 }).isEqualTo(3)
        assertThat(distances.partitionPoint(fromIndex = 2, toIndex = 4) { it < 9.0 }).isEqualTo(4)
        assertThat(distances.toDoubleArray().partitionPoint(toIndex = 4) { it < 9.0 }).isEqualTo(4)
    }

    /** A NaN compares as neither below nor above anything, so a search for one stops at the start. */
    @Test
    fun aSearchForNaNStopsAtTheStart() {
        val distances = listOf(0.0, 1.0, 2.0)

        assertThat(distances.partitionPoint { it < Double.NaN }).isEqualTo(0)
        assertThat(distances.partitionPoint { it <= Double.NaN }).isEqualTo(0)
    }

    @Test
    fun agreesWithAScanFromTheStartForEveryLengthAndTarget() {
        for (length in 0..33) {
            // Every value stands twice, so that targets fall before, on, between, and past repeats.
            val values = List(length) { (it / 2) * 2.0 }
            for (halfSteps in -2..(length * 2 + 2)) {
                val target = halfSteps / 2.0
                val expected = values.indexOfFirst { it >= target }.let { if (it < 0) length else it }

                assertWithMessage("list of $length, target $target")
                    .that(values.partitionPoint { it < target }).isEqualTo(expected)
                assertWithMessage("array of $length, target $target")
                    .that(values.toDoubleArray().partitionPoint { it < target }).isEqualTo(expected)
            }
        }
    }
}
