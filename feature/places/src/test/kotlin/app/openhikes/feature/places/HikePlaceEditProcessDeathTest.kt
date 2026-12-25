package app.openhikes.feature.places

import android.os.Bundle
import android.os.Parcel
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import app.openhikes.core.common.BoundedText
import app.openhikes.core.common.TextBound
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.ui.navigation.HikePlaceDetailRoute
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/**
 * The places as the app shows them, on a back stack whose entries each save their own state, in an
 * activity that Android ends and later builds again from what it saved.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HikePlaceEditProcessDeathTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private val hikes = FakeHikeRepository(listOf(thumseeLoop(HIKE_ID, places = listOf(BOATHOUSE, BENCH))))
    private val backStack = mutableStateListOf<NavKey>(HikePlaceDetailRoute(HIKE_ID, BOATHOUSE.id))
    private val request = mutableStateOf(false)
    private var left = false
    private lateinit var activity: ActivityController<ComponentActivity>

    @After
    fun tearDown() = activity.close()

    @Test
    fun aRestoredEditCanBeKeptOrDiscardedOnAnExternalRequest() {
        open()
        edit(name = "North Boathouse", note = "Closed in winter")
        endAppAndReturn()
        composeRule.runOnIdle { request.value = true }
        composeRule.onNodeWithText("Keep editing").performClick()
        assertFieldsShow(name = "North Boathouse", note = "Closed in winter")
        composeRule.runOnIdle {
            assertThat(left).isFalse()
            assertThat(request.value).isFalse()
            request.value = true
        }
        composeRule.onNodeWithText("Discard").performClick()
        composeRule.runOnIdle { assertThat(left).isTrue() }
    }

    @Test
    fun theFieldsComeBackAsTypedAndBackLeavesTheEditBeforeThePlace() {
        open()
        edit(name = "North Boathouse", note = "Closed in winter ")

        endAppAndReturn()

        assertFieldsShow(name = "North Boathouse", note = "Closed in winter ")
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_NAME_FIELD).assertIsNotFocused()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_NOTE_FIELD).assertIsNotFocused()
        pressBack()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_NAME_FIELD).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_TITLE).assertTextContains("Boathouse")
        assertThat(backStack).hasSize(1)
    }

    @Test
    fun twoPlacesOnTheBackStackEachKeepTheirOwnEdit() {
        open()
        edit(name = "North Boathouse", note = "Closed in winter")
        composeRule.runOnIdle { backStack += HikePlaceDetailRoute(HIKE_ID, BENCH.id) }
        edit(name = "Bench with a view", note = "Wet after rain")

        endAppAndReturn()

        assertFieldsShow(name = "Bench with a view", note = "Wet after rain")
        repeat(2) { pressBack() }
        assertThat(backStack).hasSize(1)
        assertFieldsShow(name = "North Boathouse", note = "Closed in winter")
    }

    @Test
    fun aLongPastedNoteIsBoundedBeforeRotationAndStillFitsInTheSavedState() {
        val pasted = "Schön, aber steil. ".repeat(20_000)
        open()
        val kept = BoundedText.boundedOrEmpty(pasted, TextBound.NOTES)
        edit(name = "North Boathouse", note = pasted, expectedNote = kept)

        activity.recreate()
        show(activity)
        assertFieldsShow(name = "North Boathouse", note = kept)

        assertThat(endAppAndReturn()).isLessThan(SAVED_STATE_BYTES)
        assertFieldsShow(name = "North Boathouse", note = kept)
    }

    private fun edit(name: String, note: String, expectedNote: String = note) {
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_EDIT).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_NAME_FIELD).performTextReplacement(name)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_NOTE_FIELD).performTextReplacement(note)
        assertFieldsShow(name, expectedNote)
    }

    private fun assertFieldsShow(name: String, note: String) {
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_NAME_FIELD).assertTextContains(name)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_NOTE_FIELD).assertTextContains(note)
    }

    private fun pressBack() {
        composeRule.runOnIdle { activity.get().onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
    }

    /** Ends the app behind another one, comes back to it, and answers how many bytes Android kept of it. */
    private fun endAppAndReturn(): Int {
        val saved = Bundle()
        activity.pause().stop().saveInstanceState(saved).destroy()
        val size = saved.bytes()
        open(saved)
        return size
    }

    private fun Bundle.bytes(): Int {
        val parcel = Parcel.obtain()
        return try {
            parcel.writeBundle(this)
            parcel.dataSize()
        } finally {
            parcel.recycle()
        }
    }

    private fun open(saved: Bundle = Bundle()) =
        show(Robolectric.buildActivity(ComponentActivity::class.java).setup(saved))

    /** Shows the back stack in [shown], as the app does in each activity Android builds for it. */
    private fun show(shown: ActivityController<ComponentActivity>) {
        activity = shown
        shown.get().setContent {
            OpenHikesTheme(dynamicColor = false) {
                NavDisplay(
                    backStack = backStack,
                    onBack = { backStack.removeAt(backStack.lastIndex) },
                    entryDecorators = listOf(
                        rememberSaveableStateHolderNavEntryDecorator(),
                        rememberViewModelStoreNavEntryDecorator()
                    ),
                    entryProvider = entryProvider {
                        entry<HikePlaceDetailRoute> { route ->
                            HikePlaceDetailRoute(
                                hikeId = route.hikeId,
                                placeId = route.placeId,
                                isBackRequested = request.value,
                                onBackRequestTaken = { request.value = false },
                                onBack = { left = true },
                                onOpenPlace = {},
                                onCollapseSheet = {},
                                viewModel = viewModel {
                                    hikePlaceDetailViewModel(
                                        hikeId = route.hikeId,
                                        place = listOf(BOATHOUSE, BENCH).single { it.id == route.placeId },
                                        dispatcher = Dispatchers.Main,
                                        hikes = hikes,
                                        savedState = createSavedStateHandle()
                                    )
                                }
                            )
                        }
                    }
                )
            }
        }
        composeRule.waitForIdle()
    }

    private companion object {
        val HIKE_ID = HikeId("h-edit-ended")
        val BOATHOUSE = TrailPoint(
            id = "p-boathouse",
            hikeId = HIKE_ID,
            coordinate = GeoCoordinate(47.7185, 12.8318),
            name = "Boathouse",
            symbol = TrailPlaceSymbol.SHELTER.rawValue,
            note = "Rowing boats in summer"
        )
        val BENCH = BOATHOUSE.copy(id = "p-bench", name = "Bench", note = "")

        /** Well under the megabyte or so that Android shares among everything the app saves. */
        const val SAVED_STATE_BYTES = 128 * 1024
    }
}
