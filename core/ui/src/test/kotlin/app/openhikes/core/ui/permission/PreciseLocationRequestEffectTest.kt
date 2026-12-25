package app.openhikes.core.ui.permission

import android.Manifest
import android.app.Application
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** One tap that needs precise location, from the question to what it was waiting to do. */
@RunWith(RobolectricTestRunner::class)
class PreciseLocationRequestEffectTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val restorationTester = StateRestorationTester(composeRule)
    private val screen = Screen()
    private val questions = Questions()
    private val answers = mutableListOf<Answer>()

    private var savedState = SavedStateHandle()
    private var requests by mutableStateOf(requestsFrom(savedState))
    private var isScreenOpen by mutableStateOf(true)

    /** How often the hiker has chosen something else. */
    private var choices = 0

    @Before
    fun setUp() {
        shadowOf(app).denyPermissions(*LOCATION)
        restorationTester.setContent {
            val current = requests
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides questions,
                LocalLifecycleOwner provides screen
            ) {
                val backStack = rememberSaveableStateHolder()
                if (isScreenOpen) {
                    backStack.SaveableStateProvider(OWNER) {
                        PreciseLocationRequestEffect(current) { fine, coarse ->
                            answers += Answer(current.takeAnswered(), fine, coarse)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun aScreenRecreatedUnderTheQuestionAsksNothingMoreAndGetsItsAnswer() {
        tap()
        assertThat(questions.asked).containsExactly(LOCATION.toList())
        moveTo(Lifecycle.State.STARTED)

        restorationTester.emulateSavedInstanceStateRestore()
        moveTo(Lifecycle.State.RESUMED)
        assertThat(questions.asked).hasSize(1)

        allow(*LOCATION)
        questions.answer(fine = true, coarse = true)
        leaveAndReturn()

        assertThat(answers).containsExactly(Answer(TAP, fine = true, coarse = true))
        assertThat(questions.asked).hasSize(1)
    }

    @Test
    fun theTapOutlivesTheProcessEndedBehindTheQuestion() {
        tap()
        moveTo(Lifecycle.State.CREATED)

        endProcessAndRestore()
        allow(*LOCATION)
        questions.answer(fine = true, coarse = true)
        moveTo(Lifecycle.State.RESUMED)

        assertThat(answers).containsExactly(Answer(TAP, fine = true, coarse = true))
        assertThat(questions.asked).hasSize(1)
    }

    @Test
    fun aQuestionWithdrawnWhileTheProcessWasGoneEndsTheTapUntilTheNextOne() {
        tap()
        moveTo(Lifecycle.State.CREATED)

        endProcessAndRestore(whileGone = questions::withdraw)
        moveTo(Lifecycle.State.RESUMED)
        leaveAndReturn()

        assertThat(questions.asked).hasSize(1)
        assertThat(answers).isEmpty()
        assertThat(requests.takeAnswered()).isNull()

        tap()
        assertThat(questions.asked).hasSize(2)
    }

    @Test
    fun aProcessEndedWithNoAnswerNeverAsksByItself() {
        tap()
        moveTo(Lifecycle.State.CREATED)

        endProcessAndRestore()
        moveTo(Lifecycle.State.RESUMED)

        assertThat(questions.asked).hasSize(1)
        assertThat(answers).isEmpty()
    }

    @Test
    fun aWithdrawnQuestionComesBackToAScreenRecreatedBeforeItIsInFront() {
        tap()
        moveTo(Lifecycle.State.STARTED)
        questions.withdraw()

        restorationTester.emulateSavedInstanceStateRestore()
        moveTo(Lifecycle.State.RESUMED)
        assertThat(questions.asked).hasSize(2)

        allow(*LOCATION)
        questions.answer(fine = true, coarse = true)
        composeRule.waitForIdle()
        assertThat(answers).containsExactly(Answer(TAP, fine = true, coarse = true))
    }

    @Test
    fun anEmptyAnswerWithLocationAllowedLetsTheTapGoOn() {
        tap()
        allow(*LOCATION)
        questions.withdraw()
        composeRule.waitForIdle()

        assertThat(answers).containsExactly(Answer(TAP, fine = true, coarse = true))
    }

    @Test
    fun aTapBehindAnotherQuestionGoesOnOnceThatOneAllowedLocation() {
        questions.isBusy = true
        tap()
        assertThat(answers).isEmpty()

        moveTo(Lifecycle.State.STARTED)
        allow(*LOCATION)
        questions.isBusy = false
        moveTo(Lifecycle.State.RESUMED)

        assertThat(answers).containsExactly(Answer(TAP, fine = true, coarse = true))
        assertThat(questions.asked).hasSize(1)
    }

    @Test
    fun aWithdrawnQuestionComesBackAndItsRefusalIsTheAnswer() {
        tap()
        moveTo(Lifecycle.State.STARTED)
        questions.withdraw()
        assertThat(answers).isEmpty()

        moveTo(Lifecycle.State.RESUMED)
        assertThat(questions.asked).hasSize(2)
        questions.answer(fine = false, coarse = false)
        leaveAndReturn()

        assertThat(answers).containsExactly(Answer(TAP, fine = false, coarse = false))
        assertThat(questions.asked).hasSize(2)
    }

    @Test
    fun aPhoneThatWithdrawsEveryQuestionEndsAsRefused() {
        tap()
        repeat(5) {
            moveTo(Lifecycle.State.STARTED)
            questions.withdraw()
            moveTo(Lifecycle.State.RESUMED)
        }

        assertThat(questions.asked).hasSize(3)
        assertThat(answers).containsExactly(Answer(TAP, fine = false, coarse = false))
    }

    @Test
    fun aWithdrawnQuestionDoesNotComeBackOnceTheHikerChoseSomethingElse() {
        tap()
        moveTo(Lifecycle.State.STARTED)
        questions.withdraw()
        choices += 1
        moveTo(Lifecycle.State.RESUMED)
        leaveAndReturn()

        assertThat(questions.asked).hasSize(1)
        assertThat(answers).isEmpty()

        tap()
        assertThat(questions.asked).hasSize(2)
    }

    @Test
    fun anAnswerThatComesAfterTheHikerChoseSomethingElseFindsNothingWaiting() {
        tap()
        choices += 1
        isScreenOpen = false
        composeRule.waitForIdle()

        allow(*LOCATION)
        questions.answer(fine = true, coarse = true)
        isScreenOpen = true
        composeRule.waitForIdle()

        assertThat(answers).containsExactly(Answer(null, fine = true, coarse = true))
        assertThat(questions.asked).hasSize(1)
    }

    @Test
    fun everyRefusalIsAnsweredAlsoOneAndroidGivesWithoutAsking() {
        repeat(2) {
            tap()
            questions.answer(fine = false, coarse = false)
            leaveAndReturn()
        }

        assertThat(questions.asked).hasSize(2)
        assertThat(answers).containsExactly(
            Answer(TAP, fine = false, coarse = false),
            Answer(TAP, fine = false, coarse = false)
        )
    }

    @Test
    fun approximateLocationAloneIsAnsweredAsThat() {
        tap()
        allow(Manifest.permission.ACCESS_COARSE_LOCATION)
        questions.answer(fine = false, coarse = true)
        composeRule.waitForIdle()

        assertThat(answers).containsExactly(Answer(TAP, fine = false, coarse = true))
    }

    @Test
    fun withLocationAllowedNothingIsAsked() {
        allow(*LOCATION)
        tap()

        assertThat(questions.asked).isEmpty()
        assertThat(answers).containsExactly(Answer(TAP, fine = true, coarse = true))
    }

    @Test
    fun withLocationAllowedATapHandedOverGoesOnThoughItsScreenIsStillComingIn() {
        allow(*LOCATION)
        moveTo(Lifecycle.State.STARTED)
        tap(isHandedOver = true)
        assertThat(answers).containsExactly(Answer(TAP, fine = true, coarse = true))

        moveTo(Lifecycle.State.RESUMED)
        assertThat(answers).hasSize(1)
        assertThat(questions.asked).isEmpty()
    }

    @Test
    fun aTapOnTheScreenItselfWaitsUntilThatScreenIsInFront() {
        allow(*LOCATION)
        moveTo(Lifecycle.State.STARTED)
        tap()
        assertThat(answers).isEmpty()

        moveTo(Lifecycle.State.RESUMED)
        assertThat(answers).containsExactly(Answer(TAP, fine = true, coarse = true))
    }

    /** A screen the Back gesture only shows is composed, and never in front unless the hiker goes there. */
    @Test
    fun aTapStillWaitingDoesNotGoOnBecauseTheBackGestureShowsItsScreen() {
        for (isHandedOver in listOf(false, true)) {
            answers.clear()
            shadowOf(app).denyPermissions(*LOCATION)
            moveTo(Lifecycle.State.STARTED)
            tap(isHandedOver)
            cover()
            allow(*LOCATION)

            uncover()
            assertWithMessage("shown, handed over: $isHandedOver").that(answers).isEmpty()
            cover()
            assertWithMessage("let go of, handed over: $isHandedOver").that(answers).isEmpty()

            uncover()
            moveTo(Lifecycle.State.RESUMED)
            assertWithMessage("gone back to, handed over: $isHandedOver")
                .that(answers).containsExactly(Answer(TAP, fine = true, coarse = true))
        }
        assertThat(questions.asked).isEmpty()
    }

    @Test
    fun aQuestionWaitsUntilItsScreenIsInFront() {
        moveTo(Lifecycle.State.STARTED)
        tap(isHandedOver = true)
        assertThat(questions.asked).isEmpty()

        moveTo(Lifecycle.State.RESUMED)
        assertThat(questions.asked).containsExactly(LOCATION.toList())
        assertThat(answers).isEmpty()
    }

    private fun requestsFrom(savedState: SavedStateHandle) = PreciseLocationRequests(savedState) {
        val chosenBefore = choices
        val isStillWanted = { choices == chosenBefore }
        isStillWanted
    }

    private fun tap(isHandedOver: Boolean = false) {
        composeRule.runOnUiThread { requests.ask(TAP, isHandedOver) }
        composeRule.waitForIdle()
    }

    /** Another screen opens over this one, which leaves the composition; its view model stays. */
    private fun cover() {
        isScreenOpen = false
        composeRule.waitForIdle()
    }

    private fun uncover() {
        isScreenOpen = true
        composeRule.waitForIdle()
    }

    private fun allow(vararg permissions: String) = shadowOf(app).grantPermissions(*permissions)

    /** Only what was saved is left: what waited, and what the screen remembered. */
    private fun endProcessAndRestore(whileGone: () -> Unit = {}) {
        isScreenOpen = false
        composeRule.waitForIdle()
        whileGone()
        composeRule.runOnUiThread {
            savedState = SavedStateHandle(savedState.keys().associateWith { savedState.get<Any>(it) })
            requests = requestsFrom(savedState)
        }
        isScreenOpen = true
        composeRule.waitForIdle()
    }

    private fun leaveAndReturn() {
        moveTo(Lifecycle.State.CREATED)
        moveTo(Lifecycle.State.RESUMED)
    }

    private fun moveTo(state: Lifecycle.State) {
        composeRule.runOnUiThread { screen.lifecycle.currentState = state }
        composeRule.waitForIdle()
    }

    private data class Answer(val waited: String?, val fine: Boolean, val coarse: Boolean)

    private class Screen : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this).apply {
            currentState = Lifecycle.State.RESUMED
        }
    }

    /** Stands in for Android: keeps what was asked, and answers when the test says so. */
    private inner class Questions :
        ActivityResultRegistry(),
        ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry = this
        val asked = mutableListOf<List<String>>()

        /** Another question is up, so Android answers this one at once, with nothing. */
        var isBusy = false
        private var requestCode = 0

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?
        ) {
            this.requestCode = requestCode
            asked += (input as Array<*>).map { it.toString() }
            if (isBusy) dispatchResult(requestCode, emptyMap<String, Boolean>())
        }

        fun answer(fine: Boolean, coarse: Boolean) = deliver(
            mapOf(
                Manifest.permission.ACCESS_FINE_LOCATION to fine,
                Manifest.permission.ACCESS_COARSE_LOCATION to coarse
            )
        )

        fun withdraw() = deliver(emptyMap())

        private fun deliver(answers: Map<String, Boolean>) {
            composeRule.runOnUiThread { dispatchResult(requestCode, answers) }
        }
    }

    private companion object {
        const val OWNER = "ridge"
        const val TAP = "START"
        val LOCATION = arrayOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
    }
}
