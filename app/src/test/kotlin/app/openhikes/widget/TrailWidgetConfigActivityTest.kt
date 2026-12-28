package app.openhikes.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.JOURNEY_WAIT_MILLIS
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.WidgetSnapshotStore
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.HikeId
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeTrailWidgetPins
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.testing.JourneyApplication_Application
import app.openhikes.waitUntilMainLooperShows
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class TrailWidgetConfigActivityTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var hikeRepository: HikeRepository

    @Inject
    lateinit var widgetSnapshotStore: WidgetSnapshotStore

    @Inject
    lateinit var pins: FakeTrailWidgetPins

    @Inject
    lateinit var snapshotCoordinator: TrailWidgetSnapshotCoordinator

    private var importedHikeId: HikeId? = null
    private val hikeId: HikeId get() = checkNotNull(importedHikeId)
    private val selectedHike
        get() = hasTestTag(OpenHikesTestTags.widgetConfigHikeOption(hikeId.value)) and isOn()

    @Before
    fun setUp() {
        hiltRule.inject()
        // JourneyApplication replaces OpenHikesApplication. Start the same library observer
        // that checks whether the chosen hike still exists when its snapshot is written.
        snapshotCoordinator.start()
        val imported = runBlocking { hikeRepository.importGpxBytes(TestFixtures.thumseeLoopFastGpxBytes()) }
        importedHikeId = (imported as GpxImportResult.Success).importedHikes.single().id
    }

    @Test
    fun failedPinSaveKeepsSetupOpenOnThePreviousChoiceUntilTryAgainSucceeds() {
        pins.failSaves = true
        ActivityScenario.launchActivityForResult<TrailWidgetConfigActivity>(configIntent()).use { scenario ->
            pickHike()

            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.WIDGET_CONFIG_SAVE_ERROR),
                WAIT_TIMEOUT_MILLIS
            )
            assertThat(isFinishing(scenario)).isFalse()
            composeRule.onNodeWithTag(OpenHikesTestTags.WIDGET_CONFIG_SELECTED_TRAIL).assertIsOn()
            assertThat(runBlocking { pins.pinnedHikeId(WIDGET_ID) }).isNull()

            pins.failSaves = false
            composeRule.onNodeWithTag(OpenHikesTestTags.WIDGET_CONFIG_TRY_AGAIN).performClick()

            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) { isFinishing(scenario) }
            assertThat(scenario.result.resultCode).isEqualTo(Activity.RESULT_OK)
            assertThat(scenario.result.resultData.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1))
                .isEqualTo(WIDGET_ID)
            assertThat(runBlocking { pins.pinnedHikeId(WIDGET_ID) }).isEqualTo(hikeId)
            assertThat(runBlocking { widgetSnapshotStore.loadPinnedTrail(hikeId) }).isNotNull()
            assertThat(runBlocking { pins.redrawnWidgetIds() }).containsExactly(WIDGET_ID)
        }
    }

    @Test
    fun closingAfterAFailedRedrawLeavesTheWidgetUnconfigured() {
        pins.failRedraws = true
        ActivityScenario.launchActivityForResult<TrailWidgetConfigActivity>(configIntent()).use { scenario ->
            pickHike()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.WIDGET_CONFIG_SAVE_ERROR),
                WAIT_TIMEOUT_MILLIS
            )

            composeRule.onNodeWithContentDescription(CLOSE_DESCRIPTION).performClick()

            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) { isFinishing(scenario) }
            assertThat(scenario.result.resultCode).isEqualTo(Activity.RESULT_CANCELED)
            assertThat(runBlocking { pins.pinnedHikeId(WIDGET_ID) }).isNull()
        }
    }

    @Test
    fun setupForATrailStatsWidgetIsTitledForIt() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val statsWidget = AppWidgetProviderInfo().apply {
            provider = ComponentName(context, TrailStatsWidgetReceiver::class.java)
        }
        shadowOf(AppWidgetManager.getInstance(context)).addBoundWidget(WIDGET_ID, statsWidget)

        ActivityScenario.launchActivityForResult<TrailWidgetConfigActivity>(configIntent()).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasText("Trail Stats"), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithText("Trail Widget").assertDoesNotExist()
            // The window's title too: TalkBack announces it as the screen opens, and Recents shows it.
            var windowTitle: CharSequence? = null
            scenario.onActivity { activity -> windowTitle = activity.title }
            assertThat(windowTitle.toString()).isEqualTo("Trail Stats")
        }
    }

    @Test
    fun setupForATrailWidgetKeepsItsOwnWindowTitle() {
        ActivityScenario.launchActivityForResult<TrailWidgetConfigActivity>(configIntent()).use { scenario ->
            var windowTitle: CharSequence? = null
            scenario.onActivity { activity -> windowTitle = activity.title }
            assertThat(windowTitle.toString()).isEqualTo("Trail Widget")
        }
    }

    @Test
    fun aTappedHikeIsTheSelectedRowWhileItIsBeingSaved() {
        val gate = CompletableDeferred<Unit>()
        pins.saveGate = gate
        ActivityScenario.launchActivityForResult<TrailWidgetConfigActivity>(configIntent()).use { scenario ->
            pickHike()

            composeRule.waitUntilExactlyOneExists(selectedHike, WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.WIDGET_CONFIG_SELECTED_TRAIL).assertIsOff()

            gate.complete(Unit)
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) { isFinishing(scenario) }
            assertThat(scenario.result.resultCode).isEqualTo(Activity.RESULT_OK)
        }
    }

    @Test
    fun theHikeAWidgetIsPinnedToIsStillTheSelectedRowAfterRotation() {
        runBlocking { pins.savePinnedHikeId(WIDGET_ID, hikeId) }
        ActivityScenario.launchActivityForResult<TrailWidgetConfigActivity>(configIntent()).use { scenario ->
            composeRule.waitUntilExactlyOneExists(selectedHike, WAIT_TIMEOUT_MILLIS)

            scenario.recreate()

            composeRule.waitUntilExactlyOneExists(selectedHike, WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.WIDGET_CONFIG_SELECTED_TRAIL).assertIsOff()
        }
    }

    private fun pickHike() {
        val hikeOptionTag = OpenHikesTestTags.widgetConfigHikeOption(hikeId.value)
        composeRule.waitUntilExactlyOneExists(hasTestTag(hikeOptionTag), WAIT_TIMEOUT_MILLIS)
        composeRule.onNodeWithTag(hikeOptionTag).performClick()
    }

    private fun isFinishing(scenario: ActivityScenario<TrailWidgetConfigActivity>): Boolean {
        var finishing = false
        scenario.onActivity { activity -> finishing = activity.isFinishing }
        return finishing
    }

    private fun configIntent(): Intent =
        Intent(ApplicationProvider.getApplicationContext(), TrailWidgetConfigActivity::class.java)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, WIDGET_ID)

    private companion object {
        const val WIDGET_ID = 42
        const val CLOSE_DESCRIPTION = "Close"
        const val WAIT_TIMEOUT_MILLIS = JOURNEY_WAIT_MILLIS
    }
}
