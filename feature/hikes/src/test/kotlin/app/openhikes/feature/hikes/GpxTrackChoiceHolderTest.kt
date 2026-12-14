package app.openhikes.feature.hikes

import app.openhikes.core.model.GpxTrackChoiceQuestion
import app.openhikes.core.model.GpxTrackOption
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GpxTrackChoiceHolderTest {
    @Test
    fun asksWithEveryTrackTickedAndAnswersWhatIsTickedOnConfirm() = runTest {
        val holder = GpxTrackChoiceHolder()

        val answer = async { holder.choose(question("week.gpx", 3)) }
        runCurrent()

        assertThat(holder.state.value?.chosen).containsExactly(0, 1, 2)
        holder.toggle(1)
        holder.toggle(7)
        assertThat(holder.state.value?.chosen).containsExactly(0, 2)
        holder.confirm()

        assertThat(answer.await()).containsExactly(0, 2)
        assertThat(holder.state.value).isNull()
    }

    @Test
    fun cancelAnswersNone() = runTest {
        val holder = GpxTrackChoiceHolder()

        val answer = async { holder.choose(question("week.gpx", 2)) }
        runCurrent()
        holder.cancel()

        assertThat(answer.await()).isEmpty()
        assertThat(holder.state.value).isNull()
    }

    @Test
    fun aSecondQuestionWaitsForTheFirstsAnswerRatherThanReplacingIt() = runTest {
        val holder = GpxTrackChoiceHolder()

        val first = async { holder.choose(question("a.gpx", 2)) }
        runCurrent()
        val second = async { holder.choose(question("b.gpx", 2)) }
        runCurrent()
        assertThat(holder.state.value?.question?.fileName).isEqualTo("a.gpx")

        holder.confirm()
        assertThat(first.await()).containsExactly(0, 1)
        runCurrent()
        assertThat(holder.state.value?.question?.fileName).isEqualTo("b.gpx")

        holder.cancel()
        assertThat(second.await()).isEmpty()
    }

    @Test
    fun cancellingTheImportTakesTheQuestionDown() = runTest {
        val holder = GpxTrackChoiceHolder()

        val answer = async { holder.choose(question("week.gpx", 2)) }
        runCurrent()
        answer.cancel()
        runCurrent()

        assertThat(holder.state.value).isNull()
        holder.confirm()
    }

    @Test
    fun countsPlacesPastTheCapOnTheTicksAlone() = runTest {
        val holder = GpxTrackChoiceHolder()
        val question = GpxTrackChoiceQuestion(
            fileName = "week.gpx",
            tracks = listOf(option(0, placeCount = 3), option(1, placeCount = 2)),
            maxPlaces = 4
        )

        val answer = async { holder.choose(question) }
        runCurrent()
        assertThat(holder.state.value?.placesPastLimit).isEqualTo(1)
        holder.toggle(0)
        assertThat(holder.state.value?.placesPastLimit).isEqualTo(0)
        holder.cancel()
        answer.await()
    }

    private fun question(fileName: String, trackCount: Int) = GpxTrackChoiceQuestion(
        fileName = fileName,
        tracks = List(trackCount) { option(it) }
    )

    private fun option(index: Int, placeCount: Int = 0) = GpxTrackOption(
        index = index,
        title = "Day ${index + 1}",
        distanceMeters = 1_000.0,
        pointCount = 2,
        placeCount = placeCount
    )
}
