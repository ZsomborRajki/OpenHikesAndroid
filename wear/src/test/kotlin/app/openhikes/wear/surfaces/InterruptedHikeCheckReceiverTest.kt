package app.openhikes.wear.surfaces

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.TestClock
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.record.FakeWatchDistanceUnitSource
import app.openhikes.wear.record.WatchRecordingFixtures.START_MILLIS
import app.openhikes.wear.record.WatchRecordingState
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class InterruptedHikeCheckReceiverTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val watch = MutableStateFlow<WatchRecordingState>(WatchRecordingState.Loading)
    private val interrupted = FakeInterruptedHikeSurface()
    private val units = FakeWatchDistanceUnitSource()
    private val link = FakeWearableMessageLink()

    @Test
    fun aRestartOfTheWatchAndAnUpdateOfTheAppStartItAndNoOtherAppCan() {
        for (action in listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) {
            val receivers = context.packageManager
                .queryBroadcastReceivers(Intent(action).setPackage(context.packageName), 0)
                .map { it.activityInfo }
                .filter { it.name == InterruptedHikeCheckReceiver::class.java.name }
            assertWithMessage(action).that(receivers).hasSize(1)
            assertWithMessage(action).that(receivers.single().exported).isFalse()
        }
        val requested = context.packageManager
            .getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions
        assertThat(requested).asList().contains("android.permission.RECEIVE_BOOT_COMPLETED")
    }

    @Test
    fun theBroadcastLastsUntilTheHikeFoundIsInTheNotificationAndStartsNothingElse() = runTest {
        val receiver = receiverInAProcessJustStarted()

        receive(receiver, Intent.ACTION_BOOT_COMPLETED)
        assertThat(shadowOf(receiver).wentAsync()).isTrue()
        assertThat(isFinished(receiver)).isFalse()

        val hike = WatchRecordingState.Interrupted(1_260.0, START_MILLIS)
        watch.value = hike
        runCurrent()

        assertThat(interrupted.current).isEqualTo(hike)
        assertThat(isFinished(receiver)).isTrue()
        assertThat(shadowOf(context).nextStartedService).isNull()
        assertThat(link.sent).isEmpty()
    }

    @Test
    fun theBroadcastEndsWithNothingToSayWhenNoHikeWaits() = runTest {
        val receiver = receiverInAProcessJustStarted()

        receive(receiver, Intent.ACTION_MY_PACKAGE_REPLACED)
        watch.value = WatchRecordingState.Idle()
        runCurrent()

        assertThat(interrupted.shown).isEmpty()
        assertThat(isFinished(receiver)).isTrue()
    }

    @Test
    fun aJournalReadThatStallsEndsTheBroadcastInTimeAndIsStillToldWhenItCompletes() = runTest {
        val receiver = receiverInAProcessJustStarted()

        receive(receiver, Intent.ACTION_BOOT_COMPLETED)
        advanceTimeBy(BROADCAST_LIMIT_MILLIS / 2 + 1)
        assertThat(isFinished(receiver)).isTrue()
        assertThat(interrupted.shown).isEmpty()

        val hike = WatchRecordingState.Interrupted(1_260.0, START_MILLIS)
        watch.value = hike
        runCurrent()
        assertThat(interrupted.current).isEqualTo(hike)
    }

    @Test
    fun aWaitThatIsCancelledEndsTheBroadcastToo() = runTest {
        val scope = CoroutineScope(coroutineContext + Job())
        val waiting = receiverInAProcessJustStarted(scope)
        receive(waiting, Intent.ACTION_BOOT_COMPLETED)
        assertThat(isFinished(waiting)).isFalse()
        scope.cancel()
        runCurrent()
        assertThat(isFinished(waiting)).isTrue()

        val late = receiverInAProcessJustStarted(scope)
        receive(late, Intent.ACTION_BOOT_COMPLETED)
        assertThat(isFinished(late)).isTrue()
    }

    private fun TestScope.receiverInAProcessJustStarted(
        waitScope: CoroutineScope = backgroundScope
    ): InterruptedHikeCheckReceiver {
        val phone = PhoneRecordingRepository(link, TestClock(START_MILLIS), backgroundScope)
        val ongoing = object : OngoingRecordingSurface {
            override fun show(active: WatchPhoneRecordingDisplay.Active, distanceUnit: DistanceUnit) = Unit

            override fun hide() = Unit
        }
        val sync = WatchSurfacesSync(phone, watch, ongoing, interrupted, units, {}, backgroundScope)
        sync.start()
        runCurrent()
        val graph = object : InterruptedHikeCheckEntryPoint {
            override fun surfacesSync(): WatchSurfacesSync = sync

            override fun applicationScope(): CoroutineScope = waitScope
        }
        return InterruptedHikeCheckReceiver { graph }
    }

    /** Sends [action] to [receiver] alone: Robolectric registered the manifest's, which needs the app's graph. */
    private fun TestScope.receive(receiver: BroadcastReceiver, action: String) {
        shadowOf(context).registeredReceivers
            .map { it.broadcastReceiver }
            .filterIsInstance<InterruptedHikeCheckReceiver>()
            .forEach(context::unregisterReceiver)
        context.registerReceiver(receiver, IntentFilter(action), Context.RECEIVER_NOT_EXPORTED)
        context.sendBroadcast(Intent(action).setPackage(context.packageName))
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
    }

    private fun isFinished(receiver: BroadcastReceiver): Boolean =
        shadowOf(shadowOf(receiver).originalPendingResult).future.isDone

    private companion object {
        /** The shortest time Android gives a receiver before it reports the app as not responding. */
        const val BROADCAST_LIMIT_MILLIS = 10_000L
    }
}
