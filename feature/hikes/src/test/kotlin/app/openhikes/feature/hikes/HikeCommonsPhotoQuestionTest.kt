package app.openhikes.feature.hikes

import app.openhikes.core.model.HikeCommonsPhotos
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.testing.android.FakeHikeCommonsPhotoSearch
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HikeCommonsPhotoQuestionTest {
    private val hikeId = HikeId("drawn")
    private val line = listOf(RouteCoordinate(47.7180, 12.8300), RouteCoordinate(47.7200, 12.8320))
    private val edited = line + RouteCoordinate(47.7220, 12.8340)
    private val search = FakeHikeCommonsPhotoSearch()

    @Test
    fun asksAnOwedLineOnceAndLeavesAnUnansweredQuestionToTheNextOpening() = runTest {
        val question = open()
        question.onRequest(request())
        runCurrent()
        assertThat(search.questions).hasSize(1)
        assertThat(question.isSearching.value).isTrue()

        search.answer(answered = false)
        runCurrent()
        assertThat(question.isSearching.value).isFalse()

        question.onRequest(request(isEnabled = true))
        runCurrent()
        assertThat(search.questions).hasSize(1)

        open().onRequest(request())
        runCurrent()
        assertThat(search.questions).hasSize(2)
    }

    @Test
    fun theFirstPhotoLandingDoesNotWithdrawTheQuestion() = runTest {
        val question = open()
        question.onRequest(request())
        runCurrent()

        question.onRequest(request(isOwed = false))
        runCurrent()

        assertThat(search.questions.single().isOut).isTrue()
        assertThat(search.questions.single().keeps()).isTrue()
        assertThat(question.isSearching.value).isTrue()
    }

    @Test
    fun anEditWithdrawsTheQuestionAndAsksAboutTheNewLine() = runTest {
        val question = open()
        question.onRequest(request())
        runCurrent()

        question.onRequest(request(route = edited))
        runCurrent()

        val (old, new) = search.questions
        assertThat(old.isWithdrawn).isTrue()
        assertThat(old.keeps()).isFalse()
        assertThat(new.route).isEqualTo(edited)
        assertThat(new.keeps()).isTrue()
        assertThat(question.isSearching.value).isTrue()
    }

    @Test
    fun theSwitchWithdrawsTheQuestionAndOnAgainAsksOnlyALineThisOpeningNeverAsked() = runTest {
        val question = open()
        question.onRequest(request(isEnabled = false))
        runCurrent()
        assertThat(search.questions).isEmpty()

        question.onRequest(request())
        runCurrent()
        assertThat(search.questions).hasSize(1)

        question.onRequest(request(isEnabled = false))
        runCurrent()
        assertThat(search.questions.single().isWithdrawn).isTrue()
        assertThat(search.questions.single().keeps()).isFalse()
        assertThat(question.isSearching.value).isFalse()

        question.onRequest(request())
        runCurrent()
        assertThat(search.questions).hasSize(1)
    }

    @Test
    fun neverAsksWhenThisLaunchMayNotReachCommons() = runTest {
        search.isAvailable = false
        val question = open()

        question.onRequest(request())
        runCurrent()

        assertThat(search.questions).isEmpty()
        assertThat(question.isSearching.value).isFalse()
    }

    private fun TestScope.open() = HikeCommonsPhotoQuestion(hikeId, search, backgroundScope)

    private fun request(route: List<RouteCoordinate> = line, isOwed: Boolean = true, isEnabled: Boolean = true) =
        HikeCommonsPhotoQuestion.Request(
            lineRevision = HikeCommonsPhotos.lineRevision(route),
            route = route,
            isOwed = isOwed,
            isEnabled = isEnabled
        )
}
