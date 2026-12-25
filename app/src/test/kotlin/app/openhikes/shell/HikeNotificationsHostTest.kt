package app.openhikes.shell

import android.Manifest
import android.app.Application
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.location.LiveUpdateNotificationController
import app.openhikes.core.location.RecordingNotificationBuilder
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LiveUpdateKind
import app.openhikes.core.model.LiveUpdatePayload
import app.openhikes.core.model.LiveUpdateRunState
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeNotificationPoster
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** Android's notification question, asked while a hike runs without them and never before one starts. */
@RunWith(RobolectricTestRunner::class)
class HikeNotificationsHostTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val settings = FakeUserSettingsRepository()
    private val poster = FakeNotificationPoster()
    private val liveUpdates = LiveUpdateNotificationController(RecordingNotificationBuilder(app), poster, TestClock())

    @Suppress("InjectDispatcher")
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val questions = QuestionRegistry()

    private var recording = FakeRecordingController()
    private var walk = FakeTrailWalkController()
    private var process by mutableStateOf<Process?>(null)

    @Before
    fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After
    fun tearDown() = applicationScope.cancel()

    @Test
    fun aHikeStartedWithLocationAlreadyAllowedAsksOnceForNotificationsOnly() {
        launchApp()
        assertThat(questions.asked).isEmpty()

        startRecording()
        assertThat(recording.state.value.isCapturingFixes).isTrue()
        assertThat(questions.asked).containsExactly(listOf(Manifest.permission.POST_NOTIFICATIONS))

        leaveAndReturn()
        assertThat(questions.asked).hasSize(1)
    }

    @Test
    fun withNotificationsAllowedNothingIsAsked() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        launchApp()

        startRecording()

        assertThat(questions.asked).isEmpty()
        assertThat(poster.postedNotifications).isEmpty()
    }

    @Test
    fun aRefusalLeavesTheHikeRunningAndIsNotAskedAgainInThisProcessOrTheNext() {
        launchApp()
        startRecording()
        questions.answer(granted = false)
        composeRule.waitForIdle()

        assertThat(recording.state.value.isCapturingFixes).isTrue()
        assertThat(settings.currentSettings.notificationsDeclined).isTrue()

        runBlocking { recording.pause(null) }
        composeRule.waitForIdle()
        runBlocking { recording.resume(null) }
        composeRule.waitForIdle()
        assertThat(questions.asked).hasSize(1)

        launchApp()
        startRecording()
        assertThat(questions.asked).hasSize(1)
    }

    @Test
    fun aRefusalAndroidRemembersIsNotAskedAboutAgain() {
        shadowOf(app.packageManager)
            .setShouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS, true)
        launchApp()

        startRecording()

        assertThat(questions.asked).isEmpty()
    }

    @Test
    fun followingATrailAndGoingOnWithOneAskToo() {
        walk = FakeTrailWalkController(
            TrailWalkSessionState(walkedHikeId = HikeId("ridge"), phase = TrailWalkPhase.PAUSED)
        )
        launchApp()
        assertThat(questions.asked).isEmpty()

        walk.setSession(walk.sessionState.value.copy(phase = TrailWalkPhase.FOLLOWING))
        composeRule.waitForIdle()
        assertThat(questions.asked).isEmpty()

        walk.setSession(walk.sessionState.value.copy(isLocationConfirmed = true))
        composeRule.waitForIdle()

        assertThat(questions.asked).hasSize(1)
    }

    @Test
    fun aHikeThatWaitsForLocationAsksToo() {
        launchApp()
        recording.setSessionState(
            RecordingSessionState(phase = RecordingPhase.PAUSED, sessionId = "waiting", isLocationOff = true)
        )
        composeRule.waitForIdle()
        assertThat(questions.asked).hasSize(1)

        walk = FakeTrailWalkController(
            TrailWalkSessionState(
                walkedHikeId = HikeId("ridge"),
                phase = TrailWalkPhase.PAUSED,
                isLocationOff = true
            )
        )
        launchApp()
        assertThat(questions.asked).hasSize(2)
    }

    @Test
    fun aStartThatFailsAsksNothingAndTheNextOneThatRunsDoes() {
        launchApp()
        recording.setSessionState(
            RecordingSessionState(phase = RecordingPhase.WAITING_FOR_FIX, sessionId = "refused")
        )
        composeRule.waitForIdle()
        // Android refused it, so the engine takes the recording back and only the failure is left.
        runBlocking { recording.discard() }
        recording.simulateFailure(RecordingFailure.StartRefused)
        composeRule.waitForIdle()
        assertThat(questions.asked).isEmpty()

        startRecording()
        assertThat(questions.asked).hasSize(1)
    }

    @Test
    fun aHikeThatBeganWhileTheAppWasAwayAsksOnceItIsBackOnScreen() {
        launchApp()
        moveTo(Lifecycle.State.CREATED)
        startRecording()
        assertThat(questions.asked).isEmpty()

        moveTo(Lifecycle.State.RESUMED)
        assertThat(questions.asked).hasSize(1)
    }

    @Test
    fun rotatingWhileTheQuestionIsUpNeitherRepeatsItNorLosesItsAnswer() {
        val restorationTester = StateRestorationTester(composeRule)
        launchApp(restorationTester)
        startRecording()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        assertThat(questions.asked).hasSize(1)

        questions.answer(granted = false)
        composeRule.waitForIdle()
        assertThat(settings.currentSettings.notificationsDeclined).isTrue()
    }

    @Test
    fun aQuestionAndroidWithdrewComesBackDuringTheSameHikeButNotForEver() {
        launchApp()
        startRecording()
        questions.withdraw()
        composeRule.waitForIdle()
        assertThat(questions.asked).hasSize(1)

        leaveAndReturn()
        assertThat(questions.asked).hasSize(2)
        assertThat(settings.currentSettings.notificationsDeclined).isFalse()

        repeat(3) {
            questions.withdraw()
            leaveAndReturn()
        }
        assertThat(questions.asked).hasSize(3)

        runBlocking { recording.discard() }
        composeRule.waitForIdle()
        startRecording()
        assertThat(questions.asked).hasSize(4)
        questions.answer(granted = false)
        leaveAndReturn()
        assertThat(questions.asked).hasSize(4)
    }

    @Test
    fun allowingNotificationsShowsTheRunningHikesAtOnce() {
        poster.allowsNotifications = false
        launchApp()
        startRecording()
        liveUpdates.onRecordingUpdate(RUNNING_HIKE)

        moveTo(Lifecycle.State.STARTED)
        allowNotifications()
        questions.answer(granted = true)
        moveTo(Lifecycle.State.RESUMED)
        assertThat(poster.postedNotifications).hasSize(1)

        leaveAndReturn()
        assertThat(poster.postedNotifications).hasSize(1)
    }

    @Test
    fun allowingThemWithTheAppClosedShowsTheHikesWhenItOpensAgainAlsoWhilePaused() {
        poster.allowsNotifications = false
        launchApp()
        startRecording()
        liveUpdates.onRecordingUpdate(RUNNING_HIKE.copy(runState = LiveUpdateRunState.PAUSED))
        runBlocking { recording.pause(null) }
        moveTo(Lifecycle.State.DESTROYED)
        allowNotifications()

        // A new screen, so a new view model, over the same recording.
        launchApp(sameRecording = true)

        assertThat(poster.postedNotifications).hasSize(1)
        assertThat(questions.asked).hasSize(1)
    }

    @Test
    fun turningThemOnInAndroidsSettingsForgetsTheRefusal() {
        runBlocking { settings.setNotificationsDeclined(true) }
        launchApp()
        startRecording()
        assertThat(questions.asked).isEmpty()

        moveTo(Lifecycle.State.CREATED)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        moveTo(Lifecycle.State.RESUMED)

        assertThat(settings.currentSettings.notificationsDeclined).isFalse()
    }

    @Test
    fun aRefusalThatCannotBeStoredStillEndsTheAskingForThisHike() {
        launchApp()
        startRecording()
        settings.nextWriteFailure = IOException("disk full")
        questions.answer(granted = false)
        leaveAndReturn()
        runBlocking { recording.pause(null) }
        composeRule.waitForIdle()
        runBlocking { recording.resume(null) }
        composeRule.waitForIdle()

        assertThat(recording.state.value.isCapturingFixes).isTrue()
        assertThat(questions.asked).hasSize(1)
    }

    @Test
    fun simulatedLocationAsksForNoPermission() {
        launchApp(launchConfig = LaunchConfig(enableSimulatedLocation = true))

        startRecording()

        assertThat(questions.asked).isEmpty()
    }

    /** Opens the app anew: only what is stored lasts, and the recording when [sameRecording]. */
    private fun launchApp(
        restorationTester: StateRestorationTester? = null,
        launchConfig: LaunchConfig = LaunchConfig(),
        sameRecording: Boolean = false
    ) {
        val isFirst = process == null
        if (!isFirst && !sameRecording) recording = FakeRecordingController()
        process = Process(
            HikeNotificationsViewModel(
                recordingController = recording,
                trailWalkController = walk,
                launchConfigHolder = LaunchConfigHolder(launchConfig),
                userSettingsRepository = settings,
                liveUpdates = liveUpdates,
                applicationScope = applicationScope
            )
        )
        if (isFirst) {
            val content = @Composable {
                val current = checkNotNull(process)
                CompositionLocalProvider(
                    LocalActivityResultRegistryOwner provides questions,
                    LocalLifecycleOwner provides current
                ) {
                    HikeNotificationsHost(viewModel = current.viewModel)
                }
            }
            restorationTester?.setContent(content) ?: composeRule.setContent(content)
        }
        composeRule.waitForIdle()
    }

    private fun startRecording() {
        runBlocking { recording.start() }
        composeRule.waitForIdle()
    }

    private fun allowNotifications() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        poster.allowsNotifications = true
    }

    private fun leaveAndReturn() {
        moveTo(Lifecycle.State.CREATED)
        moveTo(Lifecycle.State.RESUMED)
    }

    private fun moveTo(state: Lifecycle.State) {
        composeRule.runOnUiThread { checkNotNull(process).lifecycle.currentState = state }
        composeRule.waitForIdle()
    }

    private class Process(val viewModel: HikeNotificationsViewModel) : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this).apply {
            currentState = Lifecycle.State.RESUMED
        }
    }

    /** Stands in for Android's dialog: keeps what was asked, and answers when the test says so. */
    private inner class QuestionRegistry :
        ActivityResultRegistry(),
        ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry = this
        val asked = mutableListOf<List<String>>()
        private var requestCode = 0

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?
        ) {
            this.requestCode = requestCode
            asked += (input as Array<*>).map { it.toString() }
        }

        fun answer(granted: Boolean) = deliver(mapOf(Manifest.permission.POST_NOTIFICATIONS to granted))

        fun withdraw() = deliver(emptyMap())

        private fun deliver(answers: Map<String, Boolean>) {
            composeRule.runOnUiThread { dispatchResult(requestCode, answers) }
        }
    }

    private companion object {
        val RUNNING_HIKE = LiveUpdatePayload(
            kind = LiveUpdateKind.RECORDING,
            sessionId = "fake-recording-1",
            title = "Morning Hike",
            runState = LiveUpdateRunState.RECORDING,
            distanceMeters = 100.0
        )
    }
}
