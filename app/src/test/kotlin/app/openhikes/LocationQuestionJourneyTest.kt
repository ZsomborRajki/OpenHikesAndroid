package app.openhikes

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.location.LocationPermissionStatus
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.TrailWidgetDeepLink
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import app.openhikes.widget.EXTRA_WIDGET_DEEP_LINK
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivity.PermissionsRequest
import org.robolectric.shadows.ShadowLooper

/** The first hike: Android's question about location, and what the tap was waiting to do. */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class LocationQuestionJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailWalkController: TrailWalkController

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    @Inject
    lateinit var locationFeed: FakeLocationFeed

    private val app: Application = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        hiltRule.inject()
        shadowOf(app).denyPermissions(*LOCATION, Manifest.permission.POST_NOTIFICATIONS)
        locationFeed.setPermission(LocationPermissionStatus.DENIED)
    }

    @After
    fun tearDown() = runBlocking {
        trailWalkController.endWalk()
        recordingController.discard()
        journalDir.deleteRecursively()
        locationFeed.setPermission(LocationPermissionStatus.GRANTED_FINE)
        RuntimeEnvironment.setQualifiers("w411dp-h891dp-port")
        Unit
    }

    @Test
    fun startHikeAsksOnceWhenThePhoneTurnsAndAllowStartsTheWalk() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            val question = scenario.askByStartHike()

            scenario.rotate()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.WALK_TOGGLE), JOURNEY_WAIT_MILLIS)
            assertThat(scenario.lastQuestion()).isNull()

            allowLocation()
            scenario.answer(question, PackageManager.PERMISSION_GRANTED)
            composeRule.waitUntilMainLooperShows { isWalking() }
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ACTION_ERROR).assertDoesNotExist()

            // Notifications are asked for by the shell, after location and on their own.
            composeRule.waitUntilMainLooperShows { scenario.lastQuestion() != null }
            val next = checkNotNull(scenario.lastQuestion())
            assertThat(next.requestedPermissions).asList().containsExactly(Manifest.permission.POST_NOTIFICATIONS)
            scenario.answer(next, PackageManager.PERMISSION_DENIED)
            assertThat(isWalking()).isTrue()
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ACTION_ERROR).assertDoesNotExist()
        }
    }

    @Test
    fun anEmptyAnswerToStartHikeStartsTheWalkWhenLocationIsAllowed() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            val question = scenario.askByStartHike()

            allowLocation()
            scenario.withdraw(question)

            composeRule.waitUntilMainLooperShows { isWalking() }
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ACTION_ERROR).assertDoesNotExist()
        }
    }

    @Test
    fun aScreenOpenedUnderTheQuestionEndsTheTapAndALateAllowStartsNothing() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            val question = scenario.askByStartHike()
            scenario.openRecordingByLink()

            allowLocation()
            scenario.answer(question, PackageManager.PERMISSION_GRANTED)
            scenario.goBackToTheHike()

            assertThat(isWalking()).isFalse()
            assertThat(scenario.lastQuestion()).isSameInstanceAs(question)
        }
    }

    @Test
    fun aQuestionAndroidTookBackForALinkDoesNotComeBackOverWhatTheLinkOpened() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            val question = scenario.askByStartHike()
            scenario.moveToState(Lifecycle.State.STARTED)
            scenario.withdraw(question)
            scenario.openRecordingByLink()
            assertThat(scenario.lastQuestion()).isSameInstanceAs(question)

            scenario.goBackToTheHike()
            assertThat(scenario.lastQuestion()).isSameInstanceAs(question)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ACTION_ERROR).assertDoesNotExist()
        }
    }

    @Test
    fun aRefusalShowsItsMessageAlsoTheSecondTime() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            scenario.answer(scenario.askByStartHike(), PackageManager.PERMISSION_DENIED)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_ACTION_ERROR), JOURNEY_WAIT_MILLIS)

            composeRule.onNode(
                hasClickAction() and hasAnyAncestor(hasTestTag(OpenHikesTestTags.HIKE_ACTION_ERROR))
            ).performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.HIKE_ACTION_ERROR), JOURNEY_WAIT_MILLIS)

            val first = scenario.lastQuestion()
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_TOGGLE).performClick()
            composeRule.waitUntilMainLooperShows { scenario.lastQuestion() !== first }
            scenario.answer(checkNotNull(scenario.lastQuestion()), PackageManager.PERMISSION_DENIED)

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_ACTION_ERROR), JOURNEY_WAIT_MILLIS)
            assertThat(isWalking()).isFalse()
        }
    }

    @Test
    fun recordAsksOnceWhenThePhoneTurnsAndAllowStartsTheRecording() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), JOURNEY_WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).performClick()
            val question = scenario.awaitLocationQuestion()

            scenario.rotate()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), JOURNEY_WAIT_MILLIS)
            assertThat(scenario.lastQuestion()).isNull()

            allowLocation()
            scenario.answer(question, PackageManager.PERMISSION_GRANTED)
            composeRule.waitUntilMainLooperShows { recordingController.state.value.isCapturingFixes }
        }
    }

    private fun allowLocation() {
        shadowOf(app).grantPermissions(*LOCATION)
        locationFeed.setPermission(LocationPermissionStatus.GRANTED_FINE)
    }

    private fun isWalking(): Boolean = trailWalkController.sessionState.value.phase == TrailWalkPhase.FOLLOWING

    private fun ActivityScenario<MainActivity>.askByStartHike(): PermissionsRequest {
        val hike = hasText("Thumsee Loop", substring = true)
        composeRule.waitUntilAtLeastOneExists(hike, JOURNEY_WAIT_MILLIS)
        composeRule.onNode(hike).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.WALK_TOGGLE), JOURNEY_WAIT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_TOGGLE).performClick()
        return awaitLocationQuestion()
    }

    private fun ActivityScenario<MainActivity>.awaitLocationQuestion(): PermissionsRequest {
        composeRule.waitUntilMainLooperShows { lastQuestion() != null }
        val question = checkNotNull(lastQuestion())
        assertThat(question.requestedPermissions).asList().containsExactlyElementsIn(LOCATION)
        return question
    }

    /** Opens the recording screen as a widget does: the link lands before the app is in front again. */
    private fun ActivityScenario<MainActivity>.openRecordingByLink() {
        val link = Intent(app, MainActivity::class.java)
            .putExtra(EXTRA_WIDGET_DEEP_LINK, TrailWidgetDeepLink.recordingUri())
        deliverNewIntentKeepingLaunchIntent(link)
        moveToState(Lifecycle.State.RESUMED)
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), JOURNEY_WAIT_MILLIS)
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.WALK_TOGGLE), JOURNEY_WAIT_MILLIS)
    }

    private fun ActivityScenario<MainActivity>.goBackToTheHike() {
        onActivity { activity -> activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), JOURNEY_WAIT_MILLIS)
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.WALK_TOGGLE), JOURNEY_WAIT_MILLIS)
        ShadowLooper.idleMainLooper()
        composeRule.waitForIdle()
    }

    /** Turns the phone, which recreates the activity with the sheet docked at the side. */
    private fun ActivityScenario<MainActivity>.rotate() {
        RuntimeEnvironment.setQualifiers("w800dp-h400dp-land")
        recreate()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SIDE_PANEL), JOURNEY_WAIT_MILLIS)
        composeRule.waitForIdle()
    }

    /** What the activity now on screen last asked for: one just recreated has asked for nothing yet. */
    private fun ActivityScenario<MainActivity>.lastQuestion(): PermissionsRequest? {
        var request: PermissionsRequest? = null
        onActivity { activity -> request = shadowOf(activity).lastRequestedPermission }
        return request
    }

    private fun ActivityScenario<MainActivity>.answer(question: PermissionsRequest, answer: Int) = deliver(
        question,
        Intent()
            .putExtra("android.content.pm.extra.REQUEST_PERMISSIONS_NAMES", question.requestedPermissions)
            .putExtra(
                "android.content.pm.extra.REQUEST_PERMISSIONS_RESULTS",
                IntArray(question.requestedPermissions.size) { answer }
            )
    )

    /** What Android answers a question it takes back, or never put up because another one is up. */
    private fun ActivityScenario<MainActivity>.withdraw(question: PermissionsRequest) = deliver(question, null)

    /**
     * Brings the answer the way Android's dialog does. Calling `onRequestPermissionsResult` instead
     * leaves the activity thinking the dialog is still up, and the next question gets an empty answer.
     */
    private fun ActivityScenario<MainActivity>.deliver(question: PermissionsRequest, answers: Intent?) {
        onActivity { activity ->
            shadowOf(activity).internalCallDispatchActivityResult(
                "@android:requestPermissions:",
                question.requestCode,
                if (answers == null) Activity.RESULT_CANCELED else Activity.RESULT_OK,
                answers
            )
        }
        composeRule.waitForIdle()
    }

    /** Without simulated location, so permissions are read and asked for as on a phone. */
    private fun launchIntent(): Intent = Intent(app, MainActivity::class.java).apply {
        putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
        putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
        putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
        putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
        putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
        putExtra(LaunchConfigReader.EXTRA_DISABLE_AUTO_RECOVERY, "true")
        putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
    }

    private companion object {
        val LOCATION = arrayOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
    }
}
