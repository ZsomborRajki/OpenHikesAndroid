package app.openhikes.wear.ui

import android.Manifest
import android.app.Application
import android.provider.Settings
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.AnnotatedString
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.wear.compose.material3.AppScaffold
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.JunctionCue
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.core.model.WatchFollowPosition
import app.openhikes.core.model.WatchFollowReading
import app.openhikes.core.model.WatchJunctionAhead
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.core.model.WatchTrail
import app.openhikes.wear.follow.ShownJunctionCue
import app.openhikes.wear.follow.TrailFollowState
import app.openhikes.wear.record.WatchRecordingState
import app.openhikes.wear.record.WatchWalkClock
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w227dp-h227dp-round-watch")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrailScreensTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val trail = WatchTrail(
        hikeId = "hike-1",
        title = "Thumsee Loop",
        points = listOf(GeoCoordinate(47.0, 12.0), GeoCoordinate(47.01, 12.0)),
        pauseIndices = emptyList(),
        junctions = emptyList(),
        lengthMeters = 4_828.0,
        toleranceMeters = 2.0,
        sentAtEpochMillis = 1L,
        distanceUnit = DistanceUnit.METRIC
    )

    private fun following(cue: ShownJunctionCue? = null, onTrail: Boolean? = true) = TrailFollowState(
        hikeId = "hike-1",
        title = "Thumsee Loop",
        reading = WatchFollowReading(
            isOnTrail = onTrail,
            coveredFraction = 0.25,
            metersLeft = 3_600.0,
            nextJunction = WatchJunctionAhead(JunctionManeuver.KEEP_LEFT, 140.0),
            hasReachedEnd = false
        ),
        cue = cue
    )

    /** When the watch's fixes began, on the clock the screen's waits run on. */
    private fun elapsedRealtimeMillis(): Long = STARTED + composeRule.mainClock.currentTime

    private fun hikerNow() = WatchFollowPosition(
        coordinate = GeoCoordinate(47.0, 12.0),
        courseDegrees = null,
        fixEpochMillis = 0L,
        takenAtMillis = elapsedRealtimeMillis(),
        nearestOnTrail = GeoCoordinate(47.0, 12.0),
        offTrailMeters = 0.0
    )

    private val position by lazy { mutableStateOf<WatchFollowPosition?>(hikerNow()) }

    private fun content(block: @Composable () -> Unit) {
        composeRule.setContent { OpenHikesWatchTheme(useDynamicColor = false) { AppScaffold { block() } } }
    }

    @Composable
    private fun FollowScreen(
        state: TrailFollowState,
        position: State<WatchFollowPosition?> = this.position,
        distanceUnit: DistanceUnit = DistanceUnit.METRIC,
        onOpenMap: () -> Unit = {},
        onStop: () -> Unit = {},
        onDismissCue: (Int) -> Unit = {}
    ) {
        TrailFollowScreen(
            state = state,
            position = position,
            elapsedRealtimeMillis = ::elapsedRealtimeMillis,
            distanceUnit = distanceUnit,
            onOpenMap = onOpenMap,
            onStop = onStop,
            onDismissCue = onDismissCue
        )
    }

    @Test
    fun withNoTrailsTheHomeSaysHowToSendOne() {
        content {
            WatchHomeScreen(
                watch = WatchRecordingState.Idle(),
                distanceUnit = DistanceUnit.METRIC,
                waitingCount = 0,
                phone = WatchPhoneRecordingDisplay.NotRecording,
                trails = emptyList(),
                following = null,
                onOpenRecord = {},
                onOpenPhone = {},
                onOpenFollow = {},
                onOpenTrail = {}
            )
        }

        scrollTo(WatchTestTags.TRAILS_EMPTY)
        composeRule.onNodeWithTag(WatchTestTags.TRAILS_EMPTY).assertIsDisplayed()
    }

    /** Sent while the phone showed kilometers, and drawn in the miles it shows now. */
    @Test
    fun aFullWatchIsNamedAsTheHomeOpensAndNoLongerOnceThereIsRoom() {
        var isStorageFull by mutableStateOf(true)
        content {
            WatchHomeScreen(
                watch = WatchRecordingState.Idle(),
                distanceUnit = DistanceUnit.IMPERIAL,
                waitingCount = 0,
                phone = WatchPhoneRecordingDisplay.NotRecording,
                trails = listOf(trail),
                following = null,
                onOpenRecord = {},
                onOpenPhone = {},
                onOpenFollow = {},
                onOpenTrail = {},
                isStorageFull = isStorageFull
            )
        }

        composeRule.onNodeWithTag(WatchTestTags.HOME_STORAGE_NOTE)
            .assertIsDisplayed()
            .assertTextEquals("This watch is out of storage. Free up some space, then try again.")

        isStorageFull = false
        composeRule.onNodeWithTag(WatchTestTags.HOME_STORAGE_NOTE).assertDoesNotExist()
        composeRule.onNodeWithTag(WatchTestTags.RECORD_HIKE).assertIsDisplayed()
    }

    @Test
    fun aKeptTrailOpensWithItsLengthInTheHikersUnit() {
        val opened = mutableListOf<String>()
        content {
            WatchHomeScreen(
                watch = WatchRecordingState.Idle(),
                distanceUnit = DistanceUnit.IMPERIAL,
                waitingCount = 0,
                phone = WatchPhoneRecordingDisplay.NotRecording,
                trails = listOf(trail),
                following = null,
                onOpenRecord = {},
                onOpenPhone = {},
                onOpenFollow = {},
                onOpenTrail = { opened += it }
            )
        }

        scrollTo(WatchTestTags.trailRow("hike-1"))
        composeRule.onNodeWithText("3.0\u00A0mi").assertExists()
        composeRule.onNodeWithTag(WatchTestTags.trailRow("hike-1")).performClick()
        assertThat(opened).containsExactly("hike-1")
    }

    @Test
    fun theWatchsOwnHikeComesFirstAndOpensItsScreen() {
        var opened = 0
        content {
            WatchHomeScreen(
                watch = WatchRecordingState.Active(
                    walkId = "walk-1",
                    clock = WatchWalkClock(0L, 0L, isRunning = true),
                    distanceMeters = 2_414.0,
                    trailName = null,
                    hasFix = true
                ),
                distanceUnit = DistanceUnit.IMPERIAL,
                waitingCount = 0,
                phone = WatchPhoneRecordingDisplay.NotRecording,
                trails = listOf(trail),
                following = null,
                onOpenRecord = { opened++ },
                onOpenPhone = {},
                onOpenFollow = {},
                onOpenTrail = {}
            )
        }

        composeRule.onNodeWithText("Recording on this watch").assertIsDisplayed()
        composeRule.onNodeWithText("1.5\u00A0mi").assertIsDisplayed()
        composeRule.onNodeWithTag(WatchTestTags.RECORD_HIKE).performClick()
        assertThat(opened).isEqualTo(1)
    }

    @Test
    fun withNothingRecordingTheHomeOffersToRecordAndCountsWalksWaiting() {
        content {
            WatchHomeScreen(
                watch = WatchRecordingState.Idle(),
                distanceUnit = DistanceUnit.METRIC,
                waitingCount = 1,
                phone = WatchPhoneRecordingDisplay.NotRecording,
                trails = emptyList(),
                following = null,
                onOpenRecord = {},
                onOpenPhone = {},
                onOpenFollow = {},
                onOpenTrail = {}
            )
        }

        composeRule.onNodeWithText("Record a hike").assertIsDisplayed()
        composeRule.onNodeWithText("1 hike waiting for your phone").assertIsDisplayed()
        composeRule.onNodeWithText("Hike on your phone").assertExists()
    }

    @Test
    fun removingATrailAsksFirst() {
        var removed = 0
        content {
            TrailDetailScreen(
                trail = trail,
                distanceUnit = DistanceUnit.METRIC,
                isFollowing = false,
                needsPermission = false,
                serviceRefused = false,
                onFollow = {},
                onOpenFollow = {},
                onOpenMap = {},
                onRemove = { removed++ }
            )
        }

        scrollTo(WatchTestTags.REMOVE_BUTTON)
        composeRule.onNodeWithTag(WatchTestTags.REMOVE_BUTTON).performClick()
        composeRule.onNodeWithText("Remove this trail from your watch?").assertIsDisplayed()
        assertThat(removed).isEqualTo(0)

        composeRule.onNodeWithTag(WatchTestTags.REMOVE_CONFIRM).performClick()
        assertThat(removed).isEqualTo(1)
    }

    @Test
    fun aRemovalTheWatchCouldNotSaveKeepsTheTrailOpenUntilARetryTakesItAway() {
        var shown by mutableStateOf<WatchTrail?>(trail)
        var removeFailed by mutableStateOf(true)
        var gone = 0
        var removed = 0
        content {
            TrailRoute(
                trail = shown,
                distanceUnit = DistanceUnit.METRIC,
                isShelfLoaded = true,
                isFollowing = false,
                removeFailed = removeFailed,
                serviceRefused = false,
                hasPreciseLocation = { true },
                onFollow = { true },
                onOpenMap = {},
                onRemove = { removed++ },
                onFollowing = {},
                onGone = { gone++ }
            )
        }

        scrollTo(WatchTestTags.REMOVE_FAILED)
        composeRule.onNodeWithTag(WatchTestTags.REMOVE_FAILED)
            .assert(hasTextEqualTo("This watch couldn’t remove the trail. Try again."))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
        scrollTo(WatchTestTags.REMOVE_BUTTON)
        composeRule.onNodeWithTag(WatchTestTags.REMOVE_BUTTON).performClick()
        composeRule.onNodeWithTag(WatchTestTags.REMOVE_CONFIRM).performClick()
        assertThat(removed).isEqualTo(1)
        assertThat(gone).isEqualTo(0)

        removeFailed = false
        shown = null
        composeRule.waitForIdle()
        assertThat(gone).isEqualTo(1)
    }

    @Test
    fun withoutPermissionTheTrailSaysWhatFollowingNeeds() {
        content {
            TrailDetailScreen(
                trail = trail,
                distanceUnit = DistanceUnit.METRIC,
                isFollowing = false,
                needsPermission = true,
                serviceRefused = false,
                onFollow = {},
                onOpenFollow = {},
                onOpenMap = {},
                onRemove = {}
            )
        }

        scrollTo(WatchTestTags.PERMISSION_NOTE)
        composeRule.onNodeWithTag(WatchTestTags.PERMISSION_NOTE)
            .assert(hasTextEqualTo("Allow precise location to follow a trail with your watch."))
        composeRule.onNodeWithTag(WatchTestTags.FOLLOW_BUTTON).assertExists()
    }

    @Test
    fun failedFollowStartStaysOnTrailDetailShowsRefusalAndAllowsRetry() {
        var serviceRefused by mutableStateOf(false)
        var shouldStart = false
        var navigatedToFollow = 0
        content {
            TrailRoute(
                trail = trail,
                distanceUnit = DistanceUnit.METRIC,
                isShelfLoaded = true,
                isFollowing = false,
                removeFailed = false,
                serviceRefused = serviceRefused,
                hasPreciseLocation = { true },
                onFollow = {
                    if (shouldStart) {
                        serviceRefused = false
                        true
                    } else {
                        serviceRefused = true
                        false
                    }
                },
                onOpenMap = {},
                onRemove = {},
                onFollowing = { navigatedToFollow++ },
                onGone = {}
            )
        }

        scrollTo(WatchTestTags.FOLLOW_BUTTON)
        composeRule.onNodeWithTag(WatchTestTags.FOLLOW_BUTTON).performClick()
        assertThat(navigatedToFollow).isEqualTo(0)

        scrollTo(WatchTestTags.FOLLOW_REFUSAL)
        composeRule.onNodeWithTag(WatchTestTags.FOLLOW_REFUSAL)
            .assert(hasTextEqualTo("This watch couldn’t start following this trail. Try again."))
        scrollTo(WatchTestTags.FOLLOW_BUTTON)
        composeRule.onNodeWithTag(WatchTestTags.FOLLOW_BUTTON).assert(hasTextEqualTo("Try again"))

        shouldStart = true
        composeRule.onNodeWithTag(WatchTestTags.FOLLOW_BUTTON).performClick()
        assertThat(navigatedToFollow).isEqualTo(1)
        composeRule.onNodeWithTag(WatchTestTags.FOLLOW_REFUSAL).assertDoesNotExist()
    }

    @Test
    fun aFollowLocationOffStoppedOpensTheWatchsSettingAndFollowIsThereAgainOnceItIsOn() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        var locationOff by mutableStateOf(false)
        var isOn = false
        var navigatedToFollow = 0
        content {
            TrailRoute(
                trail = trail,
                distanceUnit = DistanceUnit.METRIC,
                isShelfLoaded = true,
                isFollowing = false,
                removeFailed = false,
                serviceRefused = false,
                hasPreciseLocation = { true },
                onFollow = {
                    locationOff = !isOn
                    isOn
                },
                onOpenMap = {},
                onRemove = {},
                onFollowing = { navigatedToFollow++ },
                onGone = {},
                locationOff = locationOff
            )
        }

        scrollTo(WatchTestTags.FOLLOW_BUTTON)
        composeRule.onNodeWithTag(WatchTestTags.FOLLOW_BUTTON).performClick()
        scrollTo(WatchTestTags.LOCATION_OFF_NOTE)
        composeRule.onNodeWithTag(WatchTestTags.LOCATION_OFF_NOTE)
            .assert(hasTextEqualTo("Location is off on this watch. Turn it on in Settings, then come back here."))
        composeRule.onNodeWithTag(WatchTestTags.FOLLOW_BUTTON).assertDoesNotExist()
        scrollTo(WatchTestTags.LOCATION_SETTINGS)
        composeRule.onNodeWithTag(WatchTestTags.LOCATION_SETTINGS).performClick()
        assertThat(shadowOf(application).nextStartedActivity.action)
            .isEqualTo(Settings.ACTION_LOCATION_SOURCE_SETTINGS)

        isOn = true
        locationOff = false
        scrollTo(WatchTestTags.FOLLOW_BUTTON)
        composeRule.onNodeWithTag(WatchTestTags.FOLLOW_BUTTON).assert(hasTextEqualTo("Follow"))
        assertThat(navigatedToFollow).isEqualTo(0)
        composeRule.onNodeWithTag(WatchTestTags.FOLLOW_BUTTON).performClick()
        assertThat(navigatedToFollow).isEqualTo(1)
    }

    @Test
    fun aRefusalAfterPreciseLocationWasAllowedInSettingsReplacesThePermissionPrompt() {
        var precise = false
        var serviceRefused by mutableStateOf(false)
        var navigatedToFollow = 0
        val deniedRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?
            ) {
                dispatchResult(requestCode, mapOf(Manifest.permission.ACCESS_FINE_LOCATION to false))
            }
        }
        content {
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides object : ActivityResultRegistryOwner {
                    override val activityResultRegistry = deniedRegistry
                }
            ) {
                TrailRoute(
                    trail = trail,
                    distanceUnit = DistanceUnit.METRIC,
                    isShelfLoaded = true,
                    isFollowing = false,
                    removeFailed = false,
                    serviceRefused = serviceRefused,
                    hasPreciseLocation = { precise },
                    onFollow = {
                        serviceRefused = true
                        false
                    },
                    onOpenMap = {},
                    onRemove = {},
                    onFollowing = { navigatedToFollow++ },
                    onGone = {}
                )
            }
        }

        scrollTo(WatchTestTags.FOLLOW_BUTTON)
        composeRule.onNodeWithTag(WatchTestTags.FOLLOW_BUTTON).performClick()
        scrollTo(WatchTestTags.PERMISSION_NOTE)
        composeRule.onNodeWithTag(WatchTestTags.PERMISSION_NOTE).assertExists()

        // Allowed in Settings while this screen stayed; Android then refuses the follow.
        precise = true
        scrollTo(WatchTestTags.FOLLOW_BUTTON)
        composeRule.onNodeWithTag(WatchTestTags.FOLLOW_BUTTON).performClick()

        assertThat(navigatedToFollow).isEqualTo(0)
        composeRule.onNodeWithTag(WatchTestTags.PERMISSION_NOTE).assertDoesNotExist()
        scrollTo(WatchTestTags.FOLLOW_REFUSAL)
        composeRule.onNodeWithTag(WatchTestTags.FOLLOW_REFUSAL).assertExists()
        scrollTo(WatchTestTags.FOLLOW_BUTTON)
        composeRule.onNodeWithTag(WatchTestTags.FOLLOW_BUTTON).assert(hasTextEqualTo("Try again"))
    }

    @Test
    fun followingShowsWhatIsLeftAndTheNextTurn() {
        content { FollowScreen(following()) }

        composeRule.onNodeWithTag(WatchTestTags.FOLLOW_STATUS).assert(hasTextEqualTo("On the trail"))
        composeRule.onNodeWithTag(WatchTestTags.FOLLOW_LEFT).assert(hasTextEqualTo("3.6\u00A0km left"))
        scrollTo(WatchTestTags.NEXT_JUNCTION)
        composeRule.onNodeWithTag(WatchTestTags.NEXT_JUNCTION)
            .assert(hasTextEqualTo("Keep left at the fork in 140\u00A0m"))
    }

    /** The home list's row, a trail's screen, and the follow with its next turn and its warning. */
    @Test
    fun aKeptTrailAndItsFollowAreInTheUnitAskedForAndNotTheTrailsOwn() {
        val screen = mutableStateOf(0)
        val cue = ShownJunctionCue(7, JunctionCue(0, JunctionManeuver.TURN_RIGHT, metersAhead = 40.0))
        content {
            when (screen.value) {
                0 -> WatchHomeScreen(
                    watch = WatchRecordingState.Idle(),
                    waitingCount = 0,
                    phone = WatchPhoneRecordingDisplay.NotRecording,
                    trails = listOf(trail),
                    following = following(),
                    distanceUnit = DistanceUnit.IMPERIAL,
                    onOpenRecord = {},
                    onOpenPhone = {},
                    onOpenFollow = {},
                    onOpenTrail = {}
                )
                1 -> TrailDetailScreen(
                    trail = trail,
                    distanceUnit = DistanceUnit.IMPERIAL,
                    isFollowing = false,
                    needsPermission = false,
                    serviceRefused = false,
                    onFollow = {},
                    onOpenFollow = {},
                    onOpenMap = {},
                    onRemove = {}
                )
                else -> FollowScreen(following(cue), distanceUnit = DistanceUnit.IMPERIAL)
            }
        }
        composeRule.onNodeWithText("2.2\u00A0mi left").assertExists()

        screen.value = 1
        composeRule.onNodeWithText("3.0\u00A0mi").assertExists()

        screen.value = 2
        composeRule.onNodeWithTag(WatchTestTags.JUNCTION_CUE).assert(hasText("150\u00A0ft", substring = true))
        scrollTo(WatchTestTags.FOLLOW_LEFT)
        composeRule.onNodeWithTag(WatchTestTags.FOLLOW_LEFT).assert(hasTextEqualTo("2.2\u00A0mi left"))
        scrollTo(WatchTestTags.NEXT_JUNCTION)
        composeRule.onNodeWithTag(WatchTestTags.NEXT_JUNCTION).assert(hasText("459\u00A0ft", substring = true))
    }

    @Test
    fun aKeptTrailAndTheOneBeingFollowedBothOpenTheirMap() {
        var opened = 0
        val isFollowScreen = mutableStateOf(false)
        content {
            if (isFollowScreen.value) {
                FollowScreen(following(), onOpenMap = { opened++ })
            } else {
                TrailDetailScreen(
                    trail = trail,
                    distanceUnit = DistanceUnit.METRIC,
                    isFollowing = false,
                    needsPermission = false,
                    serviceRefused = false,
                    onFollow = {},
                    onOpenFollow = {},
                    onOpenMap = { opened++ },
                    onRemove = {}
                )
            }
        }

        for (screen in listOf(false, true)) {
            isFollowScreen.value = screen
            composeRule.waitForIdle()
            scrollTo(WatchTestTags.OPEN_MAP)
            composeRule.onNodeWithTag(WatchTestTags.OPEN_MAP).assertTextEquals("Map").performClick()
        }

        assertThat(opened).isEqualTo(2)
    }

    @Test
    fun aJunctionWarningSaysWhichWayAndGoesWhenTapped() {
        val dismissed = mutableListOf<Int>()
        val cue = ShownJunctionCue(7, JunctionCue(0, JunctionManeuver.TURN_RIGHT, null))
        content { FollowScreen(following(cue), onDismissCue = { dismissed += it }) }

        composeRule.onNodeWithTag(WatchTestTags.JUNCTION_CUE)
            .assert(hasTextEqualTo("Turn right at the junction"))
            .performClick()
        assertThat(dismissed).contains(7)
    }

    /** The map has room for the names alone, and no link: the wording its sources ask for is here. */
    @Test
    fun theScreenTheMapOpensFromCreditsItsSourcesInFull() {
        content { FollowScreen(following()) }

        scrollTo(WatchTestTags.MAP_CREDITS)
        composeRule.onNodeWithTag(WatchTestTags.MAP_CREDITS).assert(
            hasTextEqualTo(
                "© OpenStreetMap contributors, openstreetmap.org/copyright\n" +
                    "© ESA WorldCover project 2020 / Contains modified Copernicus Sentinel data (2020) " +
                    "processed by ESA WorldCover consortium"
            )
        )
    }

    @Test
    @Config(qualifiers = "w192dp-h192dp-notround-watch")
    fun atLargeTextOnASquareWatchStopStaysReachable() {
        var stopped = 0
        RuntimeEnvironment.setFontScale(2.0f)
        content {
            FollowScreen(
                following(onTrail = null),
                position = remember { mutableStateOf(null) },
                onStop = { stopped++ }
            )
        }

        composeRule.onNodeWithTag(WatchTestTags.FOLLOW_STATUS).assert(hasTextEqualTo("Finding your location…"))
        scrollTo(WatchTestTags.STOP_FOLLOWING)
        composeRule.onNodeWithTag(WatchTestTags.STOP_FOLLOWING).performClick()
        assertThat(stopped).isEqualTo(1)
    }

    /** Into a gorge: no fix comes to say that the last one is old, so the screen has to. */
    @Test
    fun aPositionOlderThanHalfAMinuteIsNotCalledTheHikersAndIsAgainWithTheNextFix() {
        var state by mutableStateOf(following())
        composeRule.mainClock.autoAdvance = false
        content { FollowScreen(state) }

        composeRule.mainClock.advanceTimeBy(29_000)
        assertStatus("On the trail")
        composeRule.onNodeWithTag(WatchTestTags.NEXT_JUNCTION).assertExists()

        composeRule.mainClock.advanceTimeBy(2_000)
        assertStatus("Finding your location…")
        // How far the hiker had come still holds; a turn “in 140 m” from there does not.
        composeRule.onNodeWithTag(WatchTestTags.FOLLOW_LEFT).assert(hasTextEqualTo("3.6\u00A0km left"))
        composeRule.onNodeWithTag(WatchTestTags.NEXT_JUNCTION).assertDoesNotExist()

        state = following(onTrail = false)
        position.value = hikerNow()
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(100)
        assertStatus("Off the trail")
    }

    /** The watch slept with a warning up, whose eight seconds did not pass meanwhile. */
    @Test
    fun aTurnWarnedOfWhereTheSignalWasLostIsNotShownAsAheadLater() {
        val cue = ShownJunctionCue(7, JunctionCue(0, JunctionManeuver.TURN_RIGHT, metersAhead = 40.0))
        position.value = hikerNow().let { it.copy(takenAtMillis = it.takenAtMillis - 60_000L) }
        content { FollowScreen(following(cue)) }

        assertStatus("Finding your location…")
        composeRule.onNodeWithTag(WatchTestTags.JUNCTION_CUE).assertDoesNotExist()
    }

    /** The follow asks for no fix after the end, so the last one only gets older. */
    @Test
    fun aFinishedTrailStaysFinishedHoweverOldItsLastPositionIs() {
        val finished = following().let {
            it.copy(reading = it.reading.copy(hasReachedEnd = true, nextJunction = null))
        }
        content { FollowScreen(finished) }

        composeRule.mainClock.advanceTimeBy(60_000)

        assertStatus("You reached the end of the trail.")
    }

    /** Said by TalkBack as it changes: the status is one live region throughout. */
    private fun assertStatus(text: String) {
        composeRule.onNodeWithTag(WatchTestTags.FOLLOW_STATUS)
            .assert(hasTextEqualTo(text))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    private fun scrollTo(tag: String) {
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag(tag))
    }

    private fun hasTextEqualTo(text: String) =
        SemanticsMatcher.expectValue(SemanticsProperties.Text, listOf(AnnotatedString(text)))

    private companion object {
        const val STARTED = 5_000_000L
    }
}
