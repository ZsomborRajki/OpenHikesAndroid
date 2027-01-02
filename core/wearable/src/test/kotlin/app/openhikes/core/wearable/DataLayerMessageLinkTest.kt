package app.openhikes.core.wearable

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.wearable.FakeWearablePlayServices.Companion.WATCH
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A device without Play services (Robolectric's own, or the fake's) has no watch: the link answers
 * with no peers, sends nothing, and delivers no messages, without ever reaching for a Google API.
 * Once they are there, the same link works.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class DataLayerMessageLinkTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val playServices = FakeWearablePlayServices(app)
    private val link = DataLayerMessageLink(app, playServices)
    private val received = mutableListOf<WearableMessage>()

    @Test
    fun withoutPlayServicesThereAreNoPeersAndNothingIsSent() = runTest {
        val link = DataLayerMessageLink(app)
        collectMessages(link)

        assertThat(link.nearbyPeers(WatchLinkPaths.WATCH_CAPABILITY)).isEmpty()
        assertThat(link.send("node", WatchLinkPaths.RECORDING, byteArrayOf(1))).isFalse()
        assertThat(received).isEmpty()
    }

    @Test
    fun playServicesThatComeBackGiveTheSameLinkItsPeersAndSends() = runTest {
        assertThat(link.nearbyPeers(WatchLinkPaths.WATCH_CAPABILITY)).isEmpty()
        assertThat(link.send(WATCH, WatchLinkPaths.RECORDING, byteArrayOf(1))).isFalse()

        playServices.available = true

        assertThat(link.nearbyPeers(WatchLinkPaths.WATCH_CAPABILITY)).containsExactly(WATCH)
        assertThat(link.send(WATCH, WatchLinkPaths.RECORDING, byteArrayOf(1))).isTrue()
        assertThat(playServices.sentPaths).containsExactly(WatchLinkPaths.RECORDING)
    }

    @Test
    fun messagesAreHeardOncePlayServicesAreBackWithoutANewCollector() = runTest {
        collectMessages(link)
        assertThat(playServices.listeners).isEqualTo(0)

        // Another app's update, and one of Play services that leaves them unusable, change nothing.
        announce(Intent.ACTION_PACKAGE_REPLACED, "com.example.other")
        announce(Intent.ACTION_PACKAGE_REPLACED)
        assertThat(playServices.listeners).isEqualTo(0)

        playServices.available = true
        announce(Intent.ACTION_PACKAGE_REPLACED)
        playServices.deliver(WatchLinkPaths.RECORDING_REQUEST, byteArrayOf(7))
        runCurrent()

        assertThat(playServices.listeners).isEqualTo(1)
        assertThat(received.single().path).isEqualTo(WatchLinkPaths.RECORDING_REQUEST)
        assertThat(received.single().sourceNodeId).isEqualTo(WATCH)
        assertThat(packageReceivers()).isEqualTo(0)
    }

    @Test
    fun playServicesSwitchedOnAgainOrInstalledAreNoticedToo() = runTest {
        for (action in listOf(Intent.ACTION_PACKAGE_CHANGED, Intent.ACTION_PACKAGE_ADDED)) {
            val services = FakeWearablePlayServices(app)
            collectMessages(DataLayerMessageLink(app, services))

            services.available = true
            announce(action)

            assertThat(services.listeners).isEqualTo(1)
        }
    }

    /** Android's notice of it went out before anything listened for one. */
    @Test
    fun playServicesThatComeBackJustAfterTheFirstCheckAreNotMissed() = runTest {
        playServices.comesBackAfterCheck = true

        collectMessages(link)

        assertThat(playServices.listeners).isEqualTo(1)
        assertThat(packageReceivers()).isEqualTo(0)
    }

    @Test
    fun nothingIsWatchedOnceNobodyCollects() = runTest {
        val collector = backgroundScope.launch { link.messages.collect {} }
        runCurrent()
        assertThat(packageReceivers()).isEqualTo(1)

        collector.cancel()
        runCurrent()

        assertThat(packageReceivers()).isEqualTo(0)
    }

    /** Were they asked for again now and then, a phone that never has them would do so for good. */
    @Test
    fun playServicesThatStayAwayAreNotAskedForAgain() = runTest {
        collectMessages(link)
        val asked = playServices.checks

        advanceTimeBy(A_WEEK_MILLIS)
        runCurrent()

        assertThat(playServices.checks).isEqualTo(asked)
        assertThat(received).isEmpty()
    }

    @Test
    fun playServicesThatAreThereAreAskedForOnceAndNotWatched() = runTest {
        playServices.available = true
        collectMessages(link)
        link.nearbyPeers(WatchLinkPaths.WATCH_CAPABILITY)

        assertThat(playServices.listeners).isEqualTo(1)
        assertThat(playServices.checks).isEqualTo(1)
        assertThat(packageReceivers()).isEqualTo(0)
    }

    private fun TestScope.collectMessages(link: DataLayerMessageLink) {
        backgroundScope.launch { link.messages.collect { received += it } }
        runCurrent()
    }

    /** As Android announces a change of an app. */
    private fun TestScope.announce(action: String, packageName: String = "com.google.android.gms") {
        app.sendBroadcast(Intent(action, Uri.parse("package:$packageName")))
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
    }

    private fun packageReceivers(): Int = shadowOf(app).registeredReceivers.count {
        it.intentFilter.hasAction(Intent.ACTION_PACKAGE_REPLACED)
    }

    private companion object {
        const val A_WEEK_MILLIS = 7L * 24L * 60L * 60L * 1_000L
    }
}
