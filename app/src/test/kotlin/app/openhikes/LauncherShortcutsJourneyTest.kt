package app.openhikes

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutManager
import android.os.Looper
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.model.RecentHikeShortcuts
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.TrailWidgetDeepLink
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.quicksettings.QuickSettingsCommand
import app.openhikes.quicksettings.QuickSettingsCommandActivity
import app.openhikes.quicksettings.QuickSettingsCommandRelay
import app.openhikes.testing.JourneyApplication_Application
import app.openhikes.widget.EXTRA_WIDGET_DEEP_LINK
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * Launcher shortcuts from a cold start and while OpenHikes is already open: the static *Record a
 * hike* and *Make a trail* shortcuts through the trusted trampoline, and recently opened hikes.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class LauncherShortcutsJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var hikeRepository: HikeRepository

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    lateinit var trailWalkController: TrailWalkController

    @Inject
    lateinit var quickSettingsCommandRelay: QuickSettingsCommandRelay

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() = runBlocking {
        quickSettingsCommandRelay.clear()
        trailWalkController.endWalk()
        recordingController.discard()
        journalDir.deleteRecursively()
        Unit
    }

    @Test
    fun staticShortcutsReachOnlyTheNonExportedTrampolineWithTrustedCommands() {
        val shortcuts = ShortcutsXml.staticShortcuts(context).associateBy { it.id }
        val trampoline = ComponentName(context.packageName, QuickSettingsCommandActivity::class.java.name)

        assertThat(shortcuts.keys).containsExactly(RECORD_HIKE, MAKE_TRAIL).inOrder()
        assertThat(shortcuts.getValue(RECORD_HIKE).shortLabel).isEqualTo("Record hike")
        assertThat(shortcuts.getValue(RECORD_HIKE).longLabel).isEqualTo("Record a hike")
        assertThat(shortcuts.getValue(MAKE_TRAIL).longLabel).isEqualTo("Make a trail")
        // The shortcut service can use the raw resource ID as the package name even when
        // Intent.parseIntent in this process resolves the string reference correctly.
        shortcuts.values.forEach { assertThat(it.rawTargetPackage).isEqualTo(context.packageName) }
        assertThat(shortcuts.values.map { it.intent.component }).containsExactly(trampoline, trampoline)
        assertThat(shortcuts.values.map { it.intent.action }).containsExactly(Intent.ACTION_VIEW, Intent.ACTION_VIEW)
        assertThat(shortcuts.getValue(RECORD_HIKE).command()).isEqualTo(QuickSettingsCommand.START_RECORDING)
        assertThat(shortcuts.getValue(MAKE_TRAIL).command()).isEqualTo(QuickSettingsCommand.OPEN_TRAIL_MAKER)

        // No other app can start the trampoline, and its empty affinity keeps a launcher's
        // FLAG_ACTIVITY_CLEAR_TASK from clearing the hiker's open screens.
        val trampolineInfo = context.packageManager.getActivityInfo(trampoline, 0)
        assertThat(trampolineInfo.exported).isFalse()
        assertThat(trampolineInfo.taskAffinity).isNotEqualTo(context.packageName)
        val mainInfo = context.packageManager.getActivityInfo(
            ComponentName(context, MainActivity::class.java),
            PackageManager.GET_META_DATA
        )
        assertThat(mainInfo.metaData.getInt("android.app.shortcuts")).isEqualTo(R.xml.shortcuts)
    }

    @Test
    fun recordHikeShortcutFromAColdStartStartsRecordingInTheForeground() {
        val mainIntent = launchTrampolineFromLauncher(RECORD_HIKE)

        ActivityScenario.launch<MainActivity>(mainIntent.withTestLaunchConfig()).use {
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), WAIT_TIMEOUT_MILLIS)
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                recordingController.state.value.isCapturingFixes
            }
        }
    }

    @Test
    fun recordHikeShortcutWhileRecordingShowsThatRecordingInsteadOfStartingAnother() {
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java).withTestLaunchConfig()).use {
            composeRule.waitUntilAtLeastOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), WAIT_TIMEOUT_MILLIS)
            runBlocking { recordingController.start() }
            val sessionId = checkNotNull(recordingController.state.value.sessionId)

            launchTrampolineFromLauncher(RECORD_HIKE)

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), WAIT_TIMEOUT_MILLIS)
            assertThat(recordingController.state.value.sessionId).isEqualTo(sessionId)
            assertThat(recordingController.state.value.isActive).isTrue()
        }
    }

    @Test
    fun recordHikeShortcutWhileFollowingATrailAsksBeforeEndingIt() {
        ActivityScenario.launch<MainActivity>(launchIntent(seedFixture = true)).use {
            composeRule.waitUntilAtLeastOneExists(hasText("Thumsee Loop", substring = true), WAIT_TIMEOUT_MILLIS)
            val seededId = runBlocking { hikeRepository.hikes.first { it.isNotEmpty() }.first().id }
            trailWalkController.followOnceLaunched(seededId)
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                trailWalkController.sessionState.value.isWalkActive
            }

            launchTrampolineFromLauncher(RECORD_HIKE)

            composeRule.waitUntilAtLeastOneExists(hasText("End active hike to record?"), WAIT_TIMEOUT_MILLIS)
            assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.IDLE)
            assertThat(trailWalkController.sessionState.value.isWalkActive).isTrue()
        }
    }

    @Test
    fun makeTrailShortcutOpensTrailMakerFromAColdStartAndWhileOpen() {
        val coldIntent = launchTrampolineFromLauncher(MAKE_TRAIL)
        ActivityScenario.launch<MainActivity>(coldIntent.withTestLaunchConfig()).use {
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_MAKER_SCREEN), WAIT_TIMEOUT_MILLIS)
        }

        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java).withTestLaunchConfig()).use {
            composeRule.waitUntilAtLeastOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), WAIT_TIMEOUT_MILLIS)
            assertThat(composeRule.onAllNodes(hasTestTag(OpenHikesTestTags.TRAIL_MAKER_SCREEN)).fetchSemanticsNodes())
                .isEmpty()

            launchTrampolineFromLauncher(MAKE_TRAIL)

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_MAKER_SCREEN), WAIT_TIMEOUT_MILLIS)
            assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        }
    }

    @Test
    fun recentHikeShortcutOpensTheHikeFromAColdStartAndWhileOpen() {
        val shortcutManager = context.getSystemService(ShortcutManager::class.java)
        val (seededId, shortcutIntent) = ActivityScenario.launch<MainActivity>(
            launchIntent(seedFixture = true)
        ).use { scenario ->
            composeRule.waitUntilAtLeastOneExists(hasText("Thumsee Loop", substring = true), WAIT_TIMEOUT_MILLIS)
            val seededId = runBlocking { hikeRepository.hikes.first { it.isNotEmpty() }.first().id }
            val shortcutId = RecentHikeShortcuts.shortcutId(seededId)
            val openHike = Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_WIDGET_DEEP_LINK, TrailWidgetDeepLink.hikeUri(seededId))
            scenario.deliverNewIntentKeepingLaunchIntent(openHike)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), WAIT_TIMEOUT_MILLIS)

            // Opening the hike published its launcher shortcut.
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                shortcutManager.dynamicShortcuts.any {
                    it.id ==
                        shortcutId
                }
            }
            val shortcut = shortcutManager.dynamicShortcuts.single { it.id == shortcutId }
            assertThat(shortcut.shortLabel.toString()).startsWith("Thumsee Loop")
            val intent = checkNotNull(shortcut.intent)

            // While open: back on the map, the shortcut opens the hike again.
            scenario.onActivity { activity -> activity.onBackPressedDispatcher.onBackPressed() }
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), WAIT_TIMEOUT_MILLIS)
            scenario.deliverNewIntentKeepingLaunchIntent(Intent(intent))
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), WAIT_TIMEOUT_MILLIS)
            seededId to intent
        }
        assertThat(shortcutIntent.component?.className).isEqualTo(MainActivity::class.java.name)
        assertThat(TrailWidgetDeepLink.parse(shortcutIntent.dataString))
            .isEqualTo(TrailWidgetDeepLink.Destination.Hike(seededId))

        // From a cold start, the same shortcut lands on the hike's screen.
        ActivityScenario.launch<MainActivity>(Intent(shortcutIntent).withTestLaunchConfig()).use {
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), WAIT_TIMEOUT_MILLIS)
            assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        }
    }

    /**
     * Starts [shortcutId]'s intent as a launcher does (the platform adds these flags to a static
     * shortcut) and returns the MainActivity intent the trampoline hands off to.
     */
    private fun launchTrampolineFromLauncher(shortcutId: String): Intent {
        val shortcut = ShortcutsXml.staticShortcuts(context).single { it.id == shortcutId }
        val launch = Intent(shortcut.intent).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_TASK_ON_HOME
        )
        val controller = Robolectric.buildActivity(QuickSettingsCommandActivity::class.java, launch).create()
        val activity = controller.get()
        assertThat(activity.isFinishing).isTrue()
        val handedOff = checkNotNull(Shadows.shadowOf(activity).nextStartedActivity)
        assertThat(handedOff.component?.className).isEqualTo(MainActivity::class.java.name)
        controller.destroy()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        return handedOff
    }

    private fun ShortcutsXml.StaticShortcut.command(): QuickSettingsCommand? =
        QuickSettingsCommand.fromWireValue(intent.getStringExtra(QuickSettingsCommandActivity.EXTRA_COMMAND))

    private fun launchIntent(seedFixture: Boolean): Intent = Intent(context, MainActivity::class.java)
        .withTestLaunchConfig()
        .apply { if (seedFixture) putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME) }

    private fun Intent.withTestLaunchConfig(): Intent = apply {
        putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
        putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
        putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
        putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
        putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
        putExtra(LaunchConfigReader.EXTRA_ENABLE_LOCATION, "true")
        putExtra(LaunchConfigReader.EXTRA_DISABLE_AUTO_RECOVERY, "true")
    }

    private companion object {
        const val RECORD_HIKE = "record_hike"
        const val MAKE_TRAIL = "make_trail"
        const val WAIT_TIMEOUT_MILLIS = JOURNEY_WAIT_MILLIS
    }
}
