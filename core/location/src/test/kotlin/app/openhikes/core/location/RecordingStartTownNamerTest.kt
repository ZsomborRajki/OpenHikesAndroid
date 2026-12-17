package app.openhikes.core.location

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RecordingStartTownSource
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RecordingStartTownNamerTest {
    private val start = GeoCoordinate(latitude = 47.7150, longitude = 12.8650)
    private val elsewhere = GeoCoordinate(latitude = 46.5, longitude = 11.3)

    @Test
    fun asksOncePerRecordingAboutItsFirstPoint() = runTest {
        val source = QueuedTownSource()
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val namer = RecordingStartTownNamer(source, scope)
        try {
            namer.nameStart("walk", start)
            namer.nameStart("walk", elsewhere)

            assertThat(source.asked).containsExactly(start)
            assertThat(namer.town("walk")).isNull()
            source.answer(0, "Bad Reichenhall")
            assertThat(namer.town("walk")).isEqualTo("Bad Reichenhall")
            assertThat(namer.town("another walk")).isNull()
            assertThat(namer.town(null)).isNull()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun aLateAnswerNeverNamesALaterRecording() = runTest {
        val source = QueuedTownSource()
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val namer = RecordingStartTownNamer(source, scope)
        try {
            namer.nameStart("first", start)
            namer.nameStart("second", elsewhere)
            // The first walk's town lands after the second has asked about its own.
            source.answer(0, "Bad Reichenhall")
            assertThat(namer.town("second")).isNull()
            source.answer(1, "Bolzano")
            assertThat(namer.town("second")).isEqualTo("Bolzano")

            namer.nameStart("third", start)
            namer.forget()
            source.answer(2, "Bad Reichenhall")
            assertThat(namer.town("third")).isNull()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun aFailedLookupIsNoTownAndIsNotAskedAgain() = runTest {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        var asked = 0
        val namer = RecordingStartTownNamer(
            source = RecordingStartTownSource {
                asked += 1
                throw IOException("no signal")
            },
            scope = scope
        )
        try {
            namer.nameStart("walk", start)
            namer.nameStart("walk", start)

            assertThat(namer.town("walk")).isNull()
            assertThat(asked).isEqualTo(1)
        } finally {
            scope.cancel()
        }
    }

    /** Holds every question until the test answers it by its order. */
    private class QueuedTownSource : RecordingStartTownSource {
        val asked = mutableListOf<GeoCoordinate>()
        private val answers = mutableListOf<CompletableDeferred<String?>>()

        override suspend fun townName(start: GeoCoordinate): String? {
            asked.add(start)
            val answer = CompletableDeferred<String?>()
            answers.add(answer)
            return answer.await()
        }

        fun answer(index: Int, town: String?) {
            answers[index].complete(town)
        }
    }
}
