package app.openhikes

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutManager
import android.net.Uri
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.LibraryBackupRepository
import app.openhikes.core.data.WidgetSnapshotStore
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.model.LibraryBackupState
import app.openhikes.core.model.RecentHikeShortcuts
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.TrailWidgetDeepLink
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeTrailWidgetPins
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.shortcuts.PinStateShadowShortcutManager
import app.openhikes.testing.JourneyApplication_Application
import app.openhikes.widget.EXTRA_WIDGET_DEEP_LINK
import app.openhikes.widget.TrailWidgetSnapshotCoordinator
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
import org.robolectric.annotation.Config

/**
 * What a home screen keeps of a hike while it is deleted, a widget set to it and a pinned shortcut,
 * works again by itself once the hike is restored from a backup of the library, against the app's
 * own library, backup, widget and shortcut code.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [36],
    application = JourneyApplication_Application::class,
    qualifiers = "w411dp-h891dp-port",
    shadows = [PinStateShadowShortcutManager::class]
)
class RestoredHikeSurfacesJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject lateinit var clock: TestClock

    @Inject lateinit var hikeRepository: HikeRepository

    @Inject lateinit var libraryBackupRepository: LibraryBackupRepository

    @Inject lateinit var widgetSnapshotStore: WidgetSnapshotStore

    @Inject lateinit var trailWidgetPins: FakeTrailWidgetPins

    @Inject lateinit var widgetSnapshotCoordinator: TrailWidgetSnapshotCoordinator

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()
    private val shortcutManager by lazy { context.getSystemService(ShortcutManager::class.java) }
    private val backupFile by lazy { File(context.cacheDir, "OpenHikes Library.zip") }

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() = runBlocking {
        widgetSnapshotStore.clearSelectedTrail()
        widgetSnapshotStore.prunePinnedTrails(emptySet())
        journalDir.deleteRecursively()
        backupFile.delete()
        Unit
    }

    @Test
    fun aHikeRestoredFromABackupIsBackOnItsWidgetAndItsPinnedShortcut() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            val hike = runBlocking { saveDrawnHike() }
            val shortcutId = RecentHikeShortcuts.shortcutId(hike.id)
            scenario.openHike(hike.id)
            waitFor { shortcutManager.dynamicShortcuts.any { it.id == shortcutId } }
            assertThat(
                shortcutManager.requestPinShortcut(
                    shortcutManager.dynamicShortcuts.single { it.id == shortcutId },
                    null
                )
            ).isTrue()
            pinWidgetTo(hike)
            assertThat(backUp()).isEqualTo(LibraryBackupOutcome.BackedUp(hikeCount = 1, photoCount = 0))
            scenario.closeHike()

            runBlocking { hikeRepository.deleteHike(hike.id).getOrThrow() }
            waitFor { pinnedSnapshot(hike.id) == null && selectedSnapshot() == null }
            waitFor { !pin(shortcutId).isEnabled }
            // Asked again which hikes are pinned, now that no snapshot tells: the widget still says so.
            widgetSnapshotCoordinator.onInstalledWidgetsChanged()
            composeRule.waitForIdle()

            assertThat(restore()).isEqualTo(
                LibraryBackupOutcome.Restored(restoredHikeCount = 1, alreadyPresentCount = 0, unreadableCount = 0)
            )
            waitFor { pinnedSnapshot(hike.id) != null }
            assertThat(pinnedSnapshot(hike.id)?.title).isEqualTo(hike.displayTitle)
            assertThat(pinnedSnapshot(hike.id)?.polyline).hasSize(hike.route.size)
            waitFor { pin(shortcutId).isEnabled }

            // The hike opened last before it was deleted is opened anew once it is back.
            scenario.openHike(hike.id)
            waitFor { selectedSnapshot()?.hikeId == hike.id }
        }
    }

    private suspend fun saveDrawnHike(): Hike {
        val route = listOf(
            RouteCoordinate(47.630, 12.860, elevationMeters = 520.0),
            RouteCoordinate(47.634, 12.864, elevationMeters = 610.0),
            RouteCoordinate(47.638, 12.872, elevationMeters = 700.0)
        )
        return hikeRepository.saveDrawnTrail(
            title = "Pinned Meadow Trail",
            distanceMeters = RouteGeometry.routeLengthMeters(route),
            route = route,
            madeOnEpochMillis = clock.nowEpochMillis()
        ).getOrThrow()
    }

    /** What the widget setup screen does: the hike's snapshot, then the widget's own pin. */
    private fun pinWidgetTo(hike: Hike) {
        runBlocking {
            widgetSnapshotStore.savePinnedTrail(SharedTrailSnapshot.fromHike(hike, clock.nowEpochMillis()))
            trailWidgetPins.savePinnedHikeId(PLACED_WIDGET_ID, hike.id).getOrThrow()
        }
        widgetSnapshotCoordinator.onInstalledWidgetsChanged()
        composeRule.waitForIdle()
    }

    private fun ActivityScenario<MainActivity>.openHike(hikeId: HikeId) {
        deliverNewIntentKeepingLaunchIntent(
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_WIDGET_DEEP_LINK, TrailWidgetDeepLink.hikeUri(hikeId))
        )
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), JOURNEY_WAIT_MILLIS)
    }

    private fun ActivityScenario<MainActivity>.closeHike() {
        onActivity { activity -> activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), JOURNEY_WAIT_MILLIS)
    }

    private fun backUp(): LibraryBackupOutcome {
        assertThat(libraryBackupRepository.startBackup(Uri.fromFile(backupFile).toString())).isTrue()
        return finishedOutcome()
    }

    private fun restore(): LibraryBackupOutcome {
        assertThat(libraryBackupRepository.startRestore(Uri.fromFile(backupFile).toString())).isTrue()
        return finishedOutcome()
    }

    private fun finishedOutcome(): LibraryBackupOutcome {
        waitFor { libraryBackupRepository.state.value is LibraryBackupState.Finished }
        val finished = libraryBackupRepository.state.value as LibraryBackupState.Finished
        libraryBackupRepository.dismissOutcome()
        return finished.outcome
    }

    private fun pin(shortcutId: String) = shortcutManager.pinnedShortcuts.single { it.id == shortcutId }

    private fun pinnedSnapshot(hikeId: HikeId) = runBlocking { widgetSnapshotStore.loadPinnedTrail(hikeId) }

    private fun selectedSnapshot() = runBlocking { widgetSnapshotStore.loadSelectedTrail() }

    private fun waitFor(condition: () -> Boolean) = composeRule.waitUntilMainLooperShows(condition = condition)

    private fun launchIntent(): Intent = Intent(context, MainActivity::class.java).apply {
        putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
        putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
        putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
        putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
        putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
        putExtra(LaunchConfigReader.EXTRA_DISABLE_AUTO_RECOVERY, "true")
    }

    private companion object {
        const val PLACED_WIDGET_ID = 7
    }
}
