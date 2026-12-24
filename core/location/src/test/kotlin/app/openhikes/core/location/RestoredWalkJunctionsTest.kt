package app.openhikes.core.location

import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.JunctionSpeechStatus
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.TrailJunctionRead
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A walk a new process brings back: whether the hiker ever opened the app for it, or an arrival with
 * OpenHikes closed had started it, was lost with the old one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class RestoredWalkJunctionsTest {
    private val clock = TestClock()
    private val hike = thumseeLoop()
    private val library = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike))
    private val junctions = AskedJunctions()

    @Test
    fun aWalkBroughtBackWithNoScreenReadsItsJunctionsFromThePhoneUntilTheAppIsOpened() = runTest {
        leaveAWalkBehind()
        val controller = launchProcess()

        controller.restoreAtLaunch()
        assertThat(controller.sessionState.value.isFollowing).isTrue()
        assertThat(junctions.asked).containsExactly(ON_PHONE)

        controller.onAppForegrounded()
        assertThat(junctions.asked).containsExactly(ON_PHONE, ANYWHERE).inOrder()
    }

    @Test
    fun aWalkBroughtBackByOpeningTheAppReadsItsJunctionsInFullAtOnce() = runTest {
        leaveAWalkBehind()
        val controller = launchProcess()

        controller.onAppForegrounded()
        controller.restoreAtLaunch()

        assertThat(controller.sessionState.value.isFollowing).isTrue()
        assertThat(junctions.asked.first()).isEqualTo(ANYWHERE)
        assertThat(junctions.asked).doesNotContain(ON_PHONE)
    }

    private suspend fun leaveAWalkBehind() = library.saveWalkInProgress(
        hike.id,
        TrailWalkRecord(
            hikeId = hike.id.value,
            startedAtEpochMillis = clock.nowEpochMillis(),
            routeDistanceMeters = RouteProfile.from(hike.route).totalDistanceMeters
        )
    ).getOrThrow()

    private fun TestScope.launchProcess(): DefaultTrailWalkController {
        val hikeClock = HikeClock(clock)
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        val settings = LocalFakeUserSettingsRepository(UserSettings(junctionWarningsEnabled = true))
        return DefaultTrailWalkController(
            clock = hikeClock,
            hikeRepository = library,
            userSettingsRepository = settings,
            weatherRepository = LocalFakeWeatherRepository(),
            locationFeed = LocalFakeLocationFeed(),
            recordingController = LocalFakeRecordingController(),
            notificationController = LiveUpdateNotificationController(
                builder = RecordingNotificationBuilder(ApplicationProvider.getApplicationContext()),
                poster = LocalFakeNotificationPoster(),
                clock = clock
            ),
            outings = OutingOwner(LocalFakeServiceBridge()),
            hikeReminderController = DefaultHikeReminderController(
                notifier = LocalFakeHikeReminderNotifier(),
                userSettingsRepository = settings,
                clock = hikeClock,
                applicationScope = scope
            ),
            junctionProvider = junctions,
            junctionVoice = SilentJunctionVoice(),
            appReviewPrompt = FakeAppReviewPrompt(),
            applicationScope = scope
        )
    }

    /** What each read was allowed to ask: the phone alone, or the network too. */
    private class AskedJunctions : TrailJunctionProvider {
        val asked = mutableListOf<String>()

        override suspend fun junctionsAlong(profile: RouteProfile, earlier: List<TrailJunction>): TrailJunctionRead {
            asked += ANYWHERE
            return TrailJunctionRead(emptyList())
        }

        override suspend fun junctionsOnPhone(profile: RouteProfile, earlier: List<TrailJunction>): TrailJunctionRead {
            asked += ON_PHONE
            return TrailJunctionRead(emptyList(), isPartial = true, awaitsNetwork = true)
        }
    }

    private class SilentJunctionVoice : JunctionVoice {
        override val speechStatus: StateFlow<JunctionSpeechStatus> = MutableStateFlow(JunctionSpeechStatus.READY)

        override fun speak(prompt: JunctionSpeechPrompt) = Unit

        override fun stopSpeaking() = Unit
    }

    private companion object {
        const val ON_PHONE = "phone"
        const val ANYWHERE = "anywhere"

        fun thumseeLoop(): Hike {
            val parsed = GpxParser.parseAll(TestFixtures.thumseeLoopFastGpxBytes()) as GpxParseResult.Success
            val track = parsed.value.first()
            return Hike(
                id = HikeId("thumsee-1"),
                title = TestFixtures.THUMSEE_LOOP_FAST_TITLE,
                distanceMeters = track.distanceMeters,
                dateEpochMillis = 1_781_510_400_000L,
                autoFollowEnabled = true,
                route = track.route
            )
        }
    }
}
