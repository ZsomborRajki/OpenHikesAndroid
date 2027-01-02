package app.openhikes.feature.hikes

import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeListSort
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.LeftOutPhotos
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HikeLibraryScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun linkRemovalCanBeRetriedEvenAfterTheLastHikeIsGone() {
        var removal by mutableStateOf(HikeLibraryUiState.LinkRemoval.PENDING)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeLibraryScreen(
                    uiState = HikeLibraryUiState(linkRemoval = removal),
                    onOpenHike = {},
                    onRequestDelete = {},
                    onConfirmDelete = {},
                    onCancelDelete = {},
                    onRetryLinkRemoval = { removal = HikeLibraryUiState.LinkRemoval.RETRYING }
                )
            }
        }

        val retry = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LINK_RETRY_BUTTON)
        composeRule.onNodeWithText("Some shared links may still work.", substring = true).assertIsDisplayed()
        retry.assertIsDisplayed().performClick()
        retry.assertIsNotEnabled()
        removal = HikeLibraryUiState.LinkRemoval.NONE
        retry.assertDoesNotExist()
    }

    @Test
    fun aBatchShowsWhichFileIsReadOffersStopAndEndsInOneSummary() {
        var uiState by mutableStateOf(
            HikeLibraryUiState(isImporting = true, importProgress = GpxImportProgress(position = 2, total = 3))
        )
        var stopped = false
        var summaryDismissed = false
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeLibraryScreen(
                    uiState = uiState,
                    onOpenHike = {},
                    onRequestDelete = {},
                    onConfirmDelete = {},
                    onCancelDelete = {},
                    onStopImport = { stopped = true },
                    onDismissImportSummary = { summaryDismissed = true }
                )
            }
        }

        composeRule.onNodeWithText("Importing file 2 of 3…").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.IMPORT_GPX_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.IMPORT_GPX_STOP_BUTTON).assertIsDisplayed().performClick()
        assertThat(stopped).isTrue()

        uiState = HikeLibraryUiState(
            importSummary = GpxImportBatchSummary(
                importedHikeCount = 1,
                notes = listOf(GpxImportFileNote(position = 2, fileName = null, failure = GpxImportFailure.TOO_LARGE)),
                stoppedCount = 1,
                pastLimitCount = 4,
                maxFiles = 100
            )
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIBRARY_TITLE).assertIsDisplayed()
        composeRule.onNodeWithText(
            listOf(
                "Imported 1 hike.",
                "1 file couldn’t be imported.",
                "File 2: This file is too large to import.",
                "1 more file wasn’t imported, because the import was stopped.",
                "4 more files weren’t imported, because only 100 can be imported at once."
            ).joinToString(separator = "\n")
        ).assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithText("Dismiss").performClick()
        assertThat(summaryDismissed).isTrue()
    }

    @Test
    fun anImportTheLibraryRefusedSaysTheHikeWasNotAddedRatherThanThatItsFileIsBad() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeLibraryScreen(
                    uiState = HikeLibraryUiState(importError = GpxImportFailure.NOT_SAVED),
                    onOpenHike = {},
                    onRequestDelete = {},
                    onConfirmDelete = {},
                    onCancelDelete = {}
                )
            }
        }

        composeRule.onNodeWithText(
            "Couldn’t add this hike. Check that the device has storage available, then try again."
        ).assertIsDisplayed()
    }

    @Test
    fun aSummaryOfAHundredFailedFilesAtDoubleFontKeepsDismissAndTheListInReach() {
        val failed = (1..100).map { position ->
            GpxImportFileNote(
                position = position,
                fileName = "Day $position.gpx",
                failure = GpxImportFailure.UNREADABLE
            )
        }
        var dismissed = false
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2f)) {
                OpenHikesTheme(dynamicColor = false) {
                    HikeLibraryScreen(
                        uiState = HikeLibraryUiState(
                            importSummary = GpxImportBatchSummary(importedHikeCount = 0, notes = failed)
                        ),
                        onOpenHike = {},
                        onRequestDelete = {},
                        onConfirmDelete = {},
                        onCancelDelete = {},
                        onDismissImportSummary = { dismissed = true }
                    )
                }
            }
        }

        // The hundred lines scroll inside the banner: the title and Dismiss stay on the screen.
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIBRARY_TITLE).assertIsDisplayed()
        composeRule.onNodeWithText("Dismiss").assertIsDisplayed().performClick()
        assertThat(dismissed).isTrue()
    }

    @Test
    fun aRightToLeftFileNameIsIsolatedFromTheReasonAfterIt() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Text(
                    text = batchSummaryLines(
                        GpxImportBatchSummary(
                            importedHikeCount = 0,
                            notes = listOf(
                                GpxImportFileNote(1, fileName = "יום 2.gpx", failure = GpxImportFailure.UNREADABLE)
                            )
                        )
                    ).joinToString(separator = "\n")
                )
            }
        }

        // Embedded and closed, so the colon and the reason after it keep their left-to-right order.
        composeRule.onNodeWithText("\u202Bיום 2.gpx\u202C", substring = true).assertExists()
    }

    @Test
    fun aConnectedLibraryExplainsThatDeletionSyncsAndDoesNotPromiseLocalOnlyStorage() {
        val hike = sampleReorderHikes().first
        var state by mutableStateOf(HikeLibraryUiState(driveSyncEnabled = true))
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeLibraryScreen(
                    uiState = state,
                    onOpenHike = {},
                    onRequestDelete = {},
                    onConfirmDelete = {},
                    onCancelDelete = {}
                )
            }
        }
        composeRule.onNodeWithText("Google Drive sync is on").assertIsDisplayed()
        state = state.copy(hikes = listOf(hike), pendingDeleteHike = hike)
        composeRule.onNodeWithText("Google Drive", substring = true).assertIsDisplayed()
        state = state.copy(driveSyncEnabled = false)
        composeRule.onNodeWithText("Google Drive", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("from this device", substring = true).assertIsDisplayed()
        val warning = composeRule.onNodeWithText("up to five minutes after removal", substring = true)
        warning.assertDoesNotExist()
        state = state.copy(pendingDeleteHasLink = true)
        warning.assertExists()
    }

    @Test
    fun rendersEmptyPopulatedErrorAndDeleteDialogStates() {
        val sample = HikeSummary(
            id = HikeId("h1"),
            title = "Thumsee Loop",
            distanceMeters = 5200.0,
            dateEpochMillis = 1_767_225_600_000L
        )
        var uiState by mutableStateOf(HikeLibraryUiState())
        var openedId: HikeId? = null
        var confirmedDelete = false
        var importDismissed = false

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeLibraryScreen(
                    uiState = uiState,
                    onOpenHike = { openedId = it },
                    onRequestDelete = { uiState = uiState.copy(pendingDeleteHike = it) },
                    onConfirmDelete = { confirmedDelete = true },
                    onCancelDelete = { uiState = uiState.copy(pendingDeleteHike = null) },
                    onDismissImportError = { importDismissed = true }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_EMPTY_STATE).assertIsDisplayed()

        uiState = HikeLibraryUiState(
            hikes = listOf(sample),
            importError = GpxImportFailure.TOO_LARGE
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_IMPORT_ERROR).assertIsDisplayed()
        composeRule.onNodeWithText("Dismiss").performClick()
        assertThat(importDismissed).isTrue()

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRow("h1")).performClick()
        assertThat(openedId).isEqualTo(sample.id)

        // Delete is not on the row: a long press offers it, and it asks before anything goes.
        openedId = null
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRowDelete("h1")).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRow("h1")).performTouchInput { longClick() }
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRowDelete("h1")).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DELETE_DIALOG).assertIsDisplayed()
        assertThat(confirmedDelete).isFalse()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DELETE_CONFIRM_BUTTON).performClick()
        assertThat(confirmedDelete).isTrue()
        assertThat(openedId).isNull()
    }

    @Test
    fun talkBackAsksToDeleteAHikeFromItsRowAndReorderingPutsThatAway() {
        val (_, first, second) = sampleReorderHikes()
        var uiState by mutableStateOf(HikeLibraryUiState(hikes = listOf(first, second)))
        var confirmedDelete = false

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeLibraryScreen(
                    uiState = uiState,
                    onOpenHike = {},
                    onRequestDelete = { uiState = uiState.copy(pendingDeleteHike = it) },
                    onConfirmDelete = { confirmedDelete = true },
                    onCancelDelete = { uiState = uiState.copy(pendingDeleteHike = null) },
                    onEnterReorderMode = { uiState = uiState.copy(isReordering = true) }
                )
            }
        }

        assertThat(rowActionLabels(second)).containsExactly("Delete Second Valley")
        composeRule.runOnIdle { performRowAction(second, "Delete Second Valley") }
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DELETE_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("Remove “Second Valley”", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DELETE_CANCEL_BUTTON).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DELETE_DIALOG).assertDoesNotExist()
        assertThat(confirmedDelete).isFalse()

        // The long press offers reordering beside Delete; once on, a row offers only its moves.
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRow(first.id.value)).performTouchInput { longClick() }
        composeRule.onNodeWithText("Reorder Hikes").performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ORDER_DONE_BUTTON).assertIsDisplayed()
        assertThat(rowActionLabels(first)).containsExactly("Move First Ridge down")
        assertThat(rowActionLabels(second)).containsExactly("Move Second Valley up")
    }

    @Test
    fun importReportCountsPhotosLeftOutForACreditThatCouldNotBeKept() {
        val restored = HikeSummary(
            id = HikeId("h1"),
            title = "Thumsee Loop",
            distanceMeters = 0.0,
            dateEpochMillis = 0L
        )
        val report = GpxImportReport.of(
            GpxImportResult.Success(importedHikes = listOf(restored), photosLeftOut = 2)
        )
        assertThat(report).isEqualTo(GpxImportReport(importedCount = 1, offeredTrackCount = 1, photosLeftOut = 2))

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeLibraryScreen(
                    uiState = HikeLibraryUiState(hikes = listOf(restored), importReport = report),
                    onOpenHike = {},
                    onRequestDelete = {},
                    onConfirmDelete = {},
                    onCancelDelete = {}
                )
            }
        }

        composeRule.onNodeWithText(
            "2 photos by someone else weren’t imported, because their authors and licenses couldn’t be read.",
            substring = true
        ).assertIsDisplayed()
            // It arrives wherever focus is, so TalkBack reads it out as it appears.
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun aReportNamingLongFilesAtDoubleFontKeepsDismissAndTheListInReach() {
        val names = List(LeftOutPhotos.MAX_NAMES) { "W".repeat(MAX_SHOWN_FILE_NAME_CHARACTERS) + "…" }
        val report = GpxImportReport(
            importedCount = 1,
            offeredTrackCount = 1,
            tooLargePhotos = LeftOutPhotos(count = 5, fileNames = names)
        )
        var dismissed = false
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2f)) {
                OpenHikesTheme(dynamicColor = false) {
                    HikeLibraryScreen(
                        uiState = HikeLibraryUiState(importReport = report),
                        onOpenHike = {},
                        onRequestDelete = {},
                        onConfirmDelete = {},
                        onCancelDelete = {},
                        onDismissImportReport = { dismissed = true }
                    )
                }
            }
        }

        // However long the names, the banner takes no more than its share of the screen.
        val banner = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_IMPORT_REPORT).fetchSemanticsNode()
        assertThat(banner.size.height).isAtMost(180)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIBRARY_TITLE).assertIsDisplayed()
        composeRule.onNodeWithText("Dismiss").assertIsDisplayed().performClick()
        assertThat(dismissed).isTrue()
    }

    @Test
    fun historySwitchPutsTotalsInPlaceOfTheOrderAndKeepsTheActiveHikePinned() {
        val (active, first, second) = sampleReorderHikes()
        val uiState = HikeLibraryUiState(
            hikes = listOf(active, first, second),
            activeHikeId = active.id,
            recordingHikeId = active.id
        )
        var openedTotals = false
        var history by mutableStateOf(LibraryHistoryUiState())

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeLibraryScreen(
                    uiState = uiState,
                    onOpenTotals = { openedTotals = true },
                    onOpenHike = {},
                    onRequestDelete = {},
                    onConfirmDelete = {},
                    onCancelDelete = {},
                    history = history,
                    onToggleHistory = { history = history.copy(isShown = !history.isShown) }
                )
            }
        }

        // Totals stands where the order does while the History is on: the activities and their sum.
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_TOTALS_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_BUTTON)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
            .performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_BUTTON)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ORDER_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_LOADING).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRow(active.id.value)).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRow(first.id.value)).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_TOTALS_BUTTON).performClick()
        assertThat(openedTotals).isTrue()

        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_BUTTON).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_TOTALS_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ORDER_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRow(first.id.value)).assertIsDisplayed()
    }

    @Test
    fun sortMenuAndReorderControlsWorkWithPinnedActiveHike() {
        val (active, first, second) = sampleReorderHikes()
        var uiState by mutableStateOf(
            HikeLibraryUiState(
                hikes = listOf(active, first, second),
                activeHikeId = active.id,
                recordingHikeId = active.id
            )
        )
        var selectedSort: HikeListSort? = null
        val moves = mutableListOf<Pair<HikeId, Int>>()

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeLibraryScreen(
                    uiState = uiState,
                    onOpenHike = {},
                    onRequestDelete = {},
                    onConfirmDelete = {},
                    onCancelDelete = {},
                    onSelectSort = { selectedSort = it },
                    onEnterReorderMode = { uiState = uiState.copy(isReordering = true) },
                    onExitReorderMode = { uiState = uiState.copy(isReordering = false) },
                    onMoveHike = { id, offset -> moves.add(id to offset) }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ORDER_BUTTON).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeSortOption(HikeListSort.HILLIEST.rawValue)).performClick()
        assertThat(selectedSort).isEqualTo(HikeListSort.HILLIEST)

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ORDER_BUTTON).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ORDER_REORDER_ACTION).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ORDER_DONE_BUTTON).assertIsDisplayed()
        // Done is the only way out of reordering, so the switch waits until it is pressed.
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_BUTTON).assertDoesNotExist()

        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRowMoveUp(active.id.value)).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRowMoveDown(active.id.value)).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRowMoveUp(first.id.value)).assertIsNotEnabled()
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRowMoveDown(first.id.value)).assertIsEnabled().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRowMoveUp(second.id.value)).assertIsEnabled().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRowMoveDown(second.id.value)).assertIsNotEnabled()
        assertThat(moves).containsExactly(first.id to 1, second.id to -1).inOrder()

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ORDER_DONE_BUTTON).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ORDER_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_BUTTON).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun theListKeepsItsPlaceAcrossAScreenOpenedOverItAndGoesToTheTopForANewOrderOrAHikeStartedMeanwhile() {
        val hikes = longLibrary()
        var uiState by mutableStateOf(HikeLibraryUiState(hikes = hikes))
        // Whether the library is on top; a screen opened over it takes it out of composition, as Nav3 does.
        var isOnTop by mutableStateOf(true)
        composeRule.setContent {
            val holder = rememberSaveableStateHolder()
            OpenHikesTheme(dynamicColor = false) {
                if (isOnTop) {
                    holder.SaveableStateProvider("home") {
                        HikeLibraryScreen(
                            uiState = uiState,
                            onOpenHike = {},
                            onRequestDelete = {},
                            onConfirmDelete = {},
                            onCancelDelete = {}
                        )
                    }
                }
            }
        }
        val deep = OpenHikesTestTags.hikeRow("h-${LONG_LIBRARY - 2}")
        val top = OpenHikesTestTags.hikeRow("h-0")
        fun scrollDeep() {
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST).performScrollToNode(hasTestTag(deep))
            composeRule.onNodeWithTag(top).assertDoesNotExist()
        }

        // Back from a hike finds the list where it was left.
        scrollDeep()
        isOnTop = false
        composeRule.waitForIdle()
        isOnTop = true
        composeRule.onNodeWithTag(deep).assertIsDisplayed()
        composeRule.onNodeWithTag(top).assertDoesNotExist()

        // A new order starts at the top, once.
        uiState = uiState.copy(sort = HikeListSort.HILLIEST)
        composeRule.onNodeWithTag(top).assertIsDisplayed()
        scrollDeep()
        isOnTop = false
        composeRule.waitForIdle()
        isOnTop = true
        composeRule.onNodeWithTag(deep).assertIsDisplayed()

        // A recording started from a screen opened over the list is pinned on top when it comes back.
        val recording =
            HikeSummary(id = HikeId("rec"), title = "Recording", distanceMeters = 0.0, dateEpochMillis = 2_000_000L)
        isOnTop = false
        composeRule.waitForIdle()
        uiState =
            uiState.copy(hikes = listOf(recording) + hikes, activeHikeId = recording.id, recordingHikeId = recording.id)
        isOnTop = true
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRow(recording.id.value)).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun aHikeMovedPastTheTopOfTheViewportStaysInSight() {
        val order = showLongLibraryBeingReordered()

        // To the very top, and then from the middle of the list, past the first hike shown.
        moveUp("h-1")
        assertThat(order().take(2)).containsExactly("h-1", "h-0").inOrder()
        assertThat(isFullyShown("h-1")).isTrue()

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST).performScrollToKey("h-10")
        repeat(3) {
            moveUp("h-12")
            assertThat(isFullyShown("h-12")).isTrue()
        }
        assertThat(order().indexOf("h-12")).isEqualTo(9)
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun aHikeMovedPastTheBottomOfTheViewportStaysInSight() {
        val order = showLongLibraryBeingReordered()
        val lastShown = order().last { isFullyShown(it) }

        repeat(2) {
            composeRule.onNodeWithTag(OpenHikesTestTags.hikeRowMoveDown(lastShown)).performClick()
            composeRule.waitForIdle()
            assertThat(isFullyShown(lastShown)).isTrue()
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun movingTheFirstHikeDownShowsTheOneThatTakesItsPlace() {
        val order = showLongLibraryBeingReordered()

        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRowMoveDown("h-0")).performClick()
        composeRule.waitForIdle()

        assertThat(order().take(2)).containsExactly("h-1", "h-0").inOrder()
        assertThat(isFullyShown("h-1")).isTrue()
        assertThat(isFullyShown("h-0")).isTrue()
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun aHikeStaysInSightWhenItsNewPlacesComeAfterTheTaps() {
        val saves = mutableListOf<() -> Unit>()
        val order = showLongLibraryBeingReordered(onSave = { saves += it })
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST).performScrollToKey("h-10")

        repeat(2) { moveUp("h-11") }
        saves.forEach { save ->
            composeRule.runOnIdle(save)
            composeRule.waitForIdle()
            assertThat(isFullyShown("h-11")).isTrue()
        }
        assertThat(order().indexOf("h-11")).isEqualTo(9)
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun aHikeArrivingAfterAMoveThatFailedDoesNotScrollTheList() {
        val saves = mutableListOf<() -> Unit>()
        var library by mutableStateOf(longLibrary())
        showLibraryBeingReordered({ library }, { library = it }, onSave = { saves += it })
        // The first move is never saved; the same one asked for again is.
        repeat(2) { moveUp("h-5") }
        composeRule.runOnIdle(saves.last())
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST).performScrollToKey("h-20")
        val top = rowTop("h-20")

        library = listOf(longLibrary().first().copy(id = HikeId("h-synced"))) + library
        composeRule.waitForIdle()

        assertThat(rowTop("h-20")).isEqualTo(top)
    }

    /** Applies each move as the view model does, once [onSave] runs it, and answers the order so far. */
    private fun showLongLibraryBeingReordered(onSave: (() -> Unit) -> Unit = { it() }): () -> List<String> {
        var library by mutableStateOf(longLibrary())
        showLibraryBeingReordered({ library }, { library = it }, onSave)
        return { library.map { it.id.value } }
    }

    private fun showLibraryBeingReordered(
        library: () -> List<HikeSummary>,
        onOrder: (List<HikeSummary>) -> Unit,
        onSave: (() -> Unit) -> Unit
    ) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeLibraryScreen(
                    uiState = HikeLibraryUiState(hikes = library(), isReordering = true),
                    onOpenHike = {},
                    onRequestDelete = {},
                    onConfirmDelete = {},
                    onCancelDelete = {},
                    onMoveHike = { id, offset ->
                        onSave {
                            val from = library().indexOfFirst { it.id == id }
                            onOrder(library().toMutableList().apply { add(from + offset, removeAt(from)) })
                        }
                    }
                )
            }
        }
    }

    private fun rowTop(hikeId: String): Float =
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRow(hikeId)).fetchSemanticsNode().positionInRoot.y

    private fun moveUp(hikeId: String) {
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRowMoveUp(hikeId)).performClick()
        composeRule.waitForIdle()
    }

    /** Whether the row is laid out wholly inside the list's viewport. */
    private fun isFullyShown(hikeId: String): Boolean {
        val row = composeRule.onAllNodesWithTag(OpenHikesTestTags.hikeRow(hikeId))
            .fetchSemanticsNodes().singleOrNull() ?: return false
        val viewport = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST).fetchSemanticsNode().boundsInRoot
        val top = row.positionInRoot.y
        return top >= viewport.top && top + row.size.height <= viewport.bottom
    }

    private fun rowActionLabels(hike: HikeSummary): List<String> =
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRow(hike.id.value))
            .fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty().map { it.label }

    private fun performRowAction(hike: HikeSummary, label: String) {
        val action = composeRule.onNodeWithTag(OpenHikesTestTags.hikeRow(hike.id.value))
            .fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()
            .single { it.label == label }
        assertThat(action.action()).isTrue()
    }

    private fun longLibrary(): List<HikeSummary> = (0 until LONG_LIBRARY).map { index ->
        HikeSummary(
            id = HikeId("h-$index"),
            title = "Hike $index",
            distanceMeters = 1_000.0,
            dateEpochMillis = 1_000_000L - index
        )
    }

    private fun sampleReorderHikes(): Triple<HikeSummary, HikeSummary, HikeSummary> = Triple(
        HikeSummary(
            id = HikeId("h-active"),
            title = "Active Walk",
            distanceMeters = 4_000.0,
            dateEpochMillis = 30_000L
        ),
        HikeSummary(id = HikeId("h-1"), title = "First Ridge", distanceMeters = 6_000.0, dateEpochMillis = 20_000L),
        HikeSummary(id = HikeId("h-2"), title = "Second Valley", distanceMeters = 9_000.0, dateEpochMillis = 10_000L)
    )

    private companion object {
        /** More hikes than the test window shows, so the list has a far end to scroll to. */
        const val LONG_LIBRARY = 30
    }
}
