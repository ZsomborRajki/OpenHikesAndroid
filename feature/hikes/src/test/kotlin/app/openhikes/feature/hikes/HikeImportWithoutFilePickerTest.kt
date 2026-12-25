package app.openhikes.feature.hikes

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeHikeLinkRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.LiveRegionReadings
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** *Import GPX* on a phone where no app opens Android’s file picker, as a work profile can have it. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HikeImportWithoutFilePickerTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val phone = shadowOf(ApplicationProvider.getApplicationContext<Application>())
    private val dispatcher = UnconfinedTestDispatcher()
    private val repo = FakeHikeRepository()
    private var importRequested by mutableStateOf(false)

    @Test
    fun everyTapSaysThatNothingWasImportedUntilItIsDismissed() {
        phone.checkActivities(true)
        val readings = LiveRegionReadings(composeRule)
        show()
        assertThat(readings.next()).isEmpty()

        tapImport()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_IMPORT_ERROR).assertIsDisplayed()
        assertThat(readings.next()).containsExactly(NO_PICKER)

        tapImport()
        assertThat(readings.next()).containsExactly(NO_PICKER)

        composeRule.onNodeWithText("Dismiss").performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_IMPORT_ERROR).assertDoesNotExist()
    }

    @Test
    fun onceThePickerIsBackOneTapOpensItOnceAndTheMessageGoes() {
        phone.checkActivities(true)
        show()
        tapImport()
        composeRule.onNodeWithText(NO_PICKER).assertIsDisplayed()

        phone.checkActivities(false)
        composeRule.waitForIdle()
        // The tap that failed is over: nothing of it is asked for later.
        assertThat(shadowOf(composeRule.activity).nextStartedActivityForResult).isNull()

        tapImport()
        val first = checkNotNull(shadowOf(composeRule.activity).nextStartedActivityForResult).intent
        assertThat(first.action).isEqualTo(Intent.ACTION_OPEN_DOCUMENT)
        answer(first, picked = null)
        composeRule.onNodeWithText(NO_PICKER).assertDoesNotExist()

        tapImport()
        answer(checkNotNull(shadowOf(composeRule.activity).nextStartedActivityForResult).intent, picked = GPX)
        assertThat(repo.importedUris).containsExactly(GPX)
        assertThat(shadowOf(composeRule.activity).nextStartedActivityForResult).isNull()
    }

    /** New words in the message of the last import would be read once for them and once for the try. */
    @Test
    fun aPickerThatDoesNotOpenAfterAFailedImportIsReadOnce() {
        val readings = LiveRegionReadings(composeRule)
        show()
        tapImport()
        answer(checkNotNull(shadowOf(composeRule.activity).nextStartedActivityForResult).intent, picked = GPX)
        assertThat(readings.next()).containsExactly(UNREADABLE)

        phone.checkActivities(true)
        tapImport()
        assertThat(readings.next()).containsExactly(NO_PICKER)
        composeRule.onNodeWithText(UNREADABLE).assertDoesNotExist()
    }

    private fun tapImport() {
        importRequested = true
        composeRule.waitForIdle()
        assertThat(importRequested).isFalse()
    }

    private fun answer(asked: Intent, picked: String?) {
        val result = if (picked == null) Activity.RESULT_CANCELED else Activity.RESULT_OK
        composeRule.runOnUiThread {
            shadowOf(composeRule.activity).receiveResult(asked, result, picked?.let { Intent().setData(Uri.parse(it)) })
        }
        composeRule.waitForIdle()
    }

    private fun show() {
        val viewModel = HikeLibraryViewModel(
            hikeRepository = repo,
            userSettingsRepository = FakeUserSettingsRepository(),
            recordingController = FakeRecordingController(),
            trailWalkController = FakeTrailWalkController(),
            mapClaimCoordinator = MapClaimCoordinator(),
            routeHighlightState = RouteHighlightState(),
            mapFocusGate = MapFocusGate(),
            hikeLinks = FakeHikeLinkRepository(),
            importLandings = GpxImportLandings(),
            defaultDispatcher = dispatcher,
            savedState = SavedStateHandle()
        )
        val history = LibraryHistoryViewModel(
            hikeRepository = repo,
            clock = TestClock(),
            zoneIdProvider = { ZoneOffset.UTC },
            defaultDispatcher = dispatcher,
            savedState = SavedStateHandle()
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeLibraryRoute(
                    onOpenHike = {},
                    onHikeDeleted = {},
                    importRequested = importRequested,
                    onImportRequestConsumed = { importRequested = false },
                    viewModel = viewModel,
                    historyViewModel = history
                )
            }
        }
        composeRule.waitForIdle()
    }

    private companion object {
        const val GPX = "content://files/ridge.gpx"
        const val UNREADABLE =
            "This file couldn’t be read. Check that it’s a .gpx file or a hike shared with its photos."
        const val NO_PICKER =
            "Couldn’t open the file picker. It may be turned off on this phone. Nothing was imported."
    }
}
