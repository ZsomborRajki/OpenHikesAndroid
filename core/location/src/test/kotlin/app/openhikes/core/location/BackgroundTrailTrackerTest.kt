package app.openhikes.core.location

import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.model.ArmedTrail
import app.openhikes.core.model.BackgroundAllowances
import app.openhikes.core.model.BackgroundLocationAccess
import app.openhikes.core.model.BackgroundTrailTrackingStatus
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.FakeArmedTrailStore
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Arming, access changes, and the fallback notice when Android refuses a start. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
internal class BackgroundTrailTrackerTest : BackgroundTrailFixture() {
    @Test
    fun withTheSwitchOffOpeningATrailArmsAndWatchesNothing() = runTest {
        settings.setBackgroundTrailTrackingEnabled(false)
        val (controller, tracker) = createTracker()

        controller.attachForegroundHike(hike, profile)

        assertThat(tracker.arming.value.status).isEqualTo(BackgroundTrailTrackingStatus.OFF)
        assertThat(store.stored).isNull()
        assertThat(watch.watchCount).isEqualTo(0)
    }

    @Test
    fun openingATrailArmsItStoresItAndWatchesForIt() = runTest {
        val (controller, tracker) = createTracker()

        controller.attachForegroundHike(hike, profile)
        controller.detachForegroundHike(hike.id)

        assertThat(tracker.arming.value.status).isEqualTo(BackgroundTrailTrackingStatus.WATCHING)
        assertThat(store.stored?.hikeId).isEqualTo(hike.id)
        assertThat(store.stored?.title).isEqualTo(hike.displayTitle)
        assertThat(store.stored?.seenAway).isFalse()
        assertThat(watch.isWatching).isTrue()
    }

    @Test
    fun aFixAwayFromTheTrailIsRememberedAsAwayAndKeepsWatching() = runTest {
        val (controller, tracker) = createTracker()
        controller.attachForegroundHike(hike, profile)

        tracker.onBackgroundFix(fixAt(FAR_FROM_TRAIL, speedMps = null, accuracyMeters = 900.0))

        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(store.stored?.seenAway).isTrue()
        assertThat(watch.isWatching).isTrue()
    }

    @Test
    fun locationAllTheTimeDeclinedWatchesNothingAndSaysWhy() = runTest {
        access.access = BackgroundLocationAccess.WHILE_IN_USE
        val (controller, tracker) = createTracker()

        controller.attachForegroundHike(hike, profile)
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))

        assertThat(tracker.arming.value.status).isEqualTo(BackgroundTrailTrackingStatus.NEEDS_LOCATION_ALL_THE_TIME)
        assertThat(watch.watchCount).isEqualTo(0)
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
    }

    @Test
    fun withNotificationsOffNothingIsWatchedAndADeliveryStartsNothing() = runTest {
        val (controller, tracker) = createArmedTracker()

        allowances.allowances = BackgroundAllowances(notifications = false, batteryUnrestricted = true)
        tracker.refreshAccess()
        assertThat(tracker.arming.value.status).isEqualTo(BackgroundTrailTrackingStatus.NEEDS_NOTIFICATIONS)
        assertThat(watch.isWatching).isFalse()

        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(0)
        assertThat(controller.sessionState.value.arrivingTrail).isNull()

        allowances.allowances = BackgroundAllowances.ALL
        tracker.refreshAccess()
        assertThat(tracker.arming.value.status).isEqualTo(BackgroundTrailTrackingStatus.WATCHING)
        assertThat(watch.isWatching).isTrue()
    }

    @Test
    fun withBatteryUseRestrictedSettingsDoesNotClaimToBeWatching() = runTest {
        allowances.allowances = BackgroundAllowances(notifications = true, batteryUnrestricted = false)
        val (_, tracker) = createArmedTracker()

        assertThat(tracker.arming.value.status).isEqualTo(BackgroundTrailTrackingStatus.BATTERY_RESTRICTED)
    }

    @Test
    fun accessLoweredLaterStopsWatchingAndGivingItBackWatchesTheSameTrailAgain() = runTest {
        val (_, tracker) = createArmedTracker()

        access.access = BackgroundLocationAccess.ALL_THE_TIME_APPROXIMATE
        tracker.refreshAccess()
        assertThat(tracker.arming.value.status).isEqualTo(BackgroundTrailTrackingStatus.NEEDS_PRECISE_LOCATION)
        assertThat(watch.isWatching).isFalse()
        assertThat(store.stored?.hikeId).isEqualTo(hike.id)

        access.access = BackgroundLocationAccess.ALL_THE_TIME
        tracker.refreshAccess()
        assertThat(tracker.arming.value.status).isEqualTo(BackgroundTrailTrackingStatus.WATCHING)
        assertThat(watch.isWatching).isTrue()
    }

    @Test
    fun accessWithdrawnWhileClosedIsNoticedByTheNextDeliveryAndStartsNothing() = runTest {
        val (controller, tracker) = createArmedTracker()
        access.access = BackgroundLocationAccess.NONE

        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))

        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(watch.isWatching).isFalse()
        assertThat(tracker.arming.value.armed?.hikeId).isEqualTo(hike.id)
    }

    @Test
    fun anUnreadableSwitchStopsWatchingButKeepsTheTrailAndTriesAgain() = runTest {
        val armed = requireNotNull(ArmedTrail.of(hike, START_TIME_MILLIS))
        store = FakeArmedTrailStore(armed)
        watch.watch()
        var reads = 0
        val flaky = object : UserSettingsRepository by settings {
            override val trackingSettings: Flow<UserSettings> = settings.userSettings.onStart {
                if (++reads == 1) throw IOException("Busy")
            }
        }

        val (_, tracker) = createTracker(trackingSettings = flaky)

        assertThat(store.stored).isEqualTo(armed)
        assertThat(store.writeCount).isEqualTo(0)
        assertThat(watch.isWatching).isFalse()
        advanceTimeBy(TRACKING_READ_RETRY_MILLIS)
        runCurrent()
        assertThat(tracker.arming.value.armed).isEqualTo(armed)
        assertThat(watch.isWatching).isTrue()
        settings.setBackgroundTrailTrackingEnabled(false)
        assertThat(watch.isWatching).isFalse()
        assertThat(store.stored).isNull()
    }

    @Test
    fun afterARebootTheStoredTrailIsWatchedAgainAndItsArrivalIsConfirmed() = runTest {
        createArmedTracker()
        // The phone restarts: the process and Android's location request are both gone.
        watch.forgetRegistration()
        val (controller, tracker) = createTracker()

        tracker.rearm()
        assertThat(watch.isWatching).isTrue()
        assertThat(tracker.arming.value.armed?.hikeId).isEqualTo(hike.id)

        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(controller.sessionState.value.arrivingTrail?.hikeId).isEqualTo(hike.id)
    }

    @Test
    fun deletingTheArmedHikeLeavesNoFence() = runTest {
        val (_, tracker) = createArmedTracker()

        hikeRepository.replaceHikes(emptyList())

        assertThat(tracker.arming.value.armed).isNull()
        assertThat(store.stored).isNull()
        assertThat(watch.isWatching).isFalse()
    }

    @Test
    fun aHikeDeletedWhileTheAppWasClosedStandsDownAtItsArrival() = runTest {
        store = FakeArmedTrailStore(requireNotNull(ArmedTrail.of(hike, START_TIME_MILLIS)).copy(seenAway = true))
        hikeRepository.replaceHikes(emptyList())
        val (controller, tracker) = createTracker()

        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))

        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(0)
        assertThat(store.stored).isNull()
        assertThat(watch.isWatching).isFalse()
    }

    @Test
    fun aLaunchOnATemporaryLibraryKeepsTheArmingThoughTheHikeReadsAsGone() = runTest {
        val armed = requireNotNull(ArmedTrail.of(hike, START_TIME_MILLIS)).copy(seenAway = true)
        store = FakeArmedTrailStore(armed)
        // The library could not be opened: the stand-in is empty, the hike is still on disk.
        hikeRepository.replaceHikes(emptyList())

        val (_, tracker) = createTracker(libraryStorage = TEMPORARY_LIBRARY)

        assertThat(tracker.arming.value.armed).isEqualTo(armed)
        assertThat(store.stored).isEqualTo(armed)
        assertThat(watch.isWatching).isTrue()
    }

    @Test
    fun anArrivalOnATemporaryLibraryStartsNothingAndForgetsNothing() = runTest {
        val armed = requireNotNull(ArmedTrail.of(hike, START_TIME_MILLIS)).copy(seenAway = true)
        store = FakeArmedTrailStore(armed)
        hikeRepository.replaceHikes(emptyList())
        val (controller, tracker) = createTracker(libraryStorage = TEMPORARY_LIBRARY)

        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))

        assertThat(serviceBridge.ensureStartedCount).isEqualTo(0)
        assertThat(controller.sessionState.value.arrivingTrail).isNull()
        assertThat(notifier.notified).isEmpty()
        assertThat(store.stored).isEqualTo(armed)
        assertThat(watch.isWatching).isTrue()
    }

    @Test
    fun turningTheSwitchOffForgetsTheTrailAndADeliveryStillInFlightStartsNothing() = runTest {
        val (controller, tracker) = createArmedTracker()

        settings.setBackgroundTrailTrackingEnabled(false)
        assertThat(store.stored).isNull()
        assertThat(watch.isWatching).isFalse()

        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(controller.sessionState.value.arrivingTrail).isNull()
    }

    @Test
    fun followThisTrailTurnedOffStandsTheArmingDown() = runTest {
        val (controller, tracker) = createArmedTracker()

        val followOff = hike.copy(autoFollowEnabled = false)
        hikeRepository.replaceHikes(listOf(followOff))
        controller.attachForegroundHike(followOff, profile)

        assertThat(tracker.arming.value.armed).isNull()
        assertThat(watch.isWatching).isFalse()
    }

    @Test
    fun aWalkTheOpenScreenStartsSpendsTheArming() = runTest {
        val (controller, tracker) = createArmedTracker()
        controller.attachForegroundHike(hike, profile)

        assertThat(controller.startByHand(hike.id)).isTrue()

        assertThat(tracker.arming.value.armed).isNull()
        assertThat(watch.isWatching).isFalse()
    }

    @Test
    fun whenAndroidRefusesTheServiceTheHikerIsToldTheyArrived() = runTest {
        val (controller, tracker) = createArmedTracker()
        serviceBridge.nextEnsureStartedError = IllegalStateException("Background start not allowed")

        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))

        assertThat(notifier.notified.map { it.hikeId }).containsExactly(hike.id)
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(controller.sessionState.value.arrivingTrail).isNull()
        assertThat(locationFeed.activeProfile.value).isNull()
        assertThat(hikeRepository.getOpenWalksInProgress().getOrThrow()).isEmpty()
        assertThat(tracker.arming.value.armed).isNull()
        assertThat(watch.isWatching).isFalse()
    }

    @Test
    fun aWalkStartedFromTheAppWithdrawsTheArrivalNotice() = runTest {
        val controller = postArrivalNotice()
        assertThat(controller.startByHand(hike.id)).isTrue()
        assertThat(notifier.showing).isNull()
    }

    @Test
    fun armingAnotherTrailWithdrawsTheArrivalNotice() = runTest {
        val controller = postArrivalNotice()
        val other = hike.copy(id = HikeId("another"))
        hikeRepository.replaceHikes(listOf(hike, other))
        controller.attachForegroundHike(other, profile)
        assertThat(store.stored?.hikeId).isEqualTo(other.id)
        assertThat(notifier.showing).isNull()
    }

    @Test
    fun switchingTrackingOffWithdrawsTheArrivalNotice() = runTest {
        postArrivalNotice()
        settings.setBackgroundTrailTrackingEnabled(false)
        assertThat(notifier.showing).isNull()
    }

    private suspend fun TestScope.postArrivalNotice(): DefaultTrailWalkController {
        val (controller, tracker) = createArmedTracker()
        serviceBridge.nextEnsureStartedError = IllegalStateException("Background start not allowed")
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(notifier.showing?.hikeId).isEqualTo(hike.id)
        return controller
    }
}
