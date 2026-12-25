package app.openhikes.watch

import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.WatchPhoneSettings
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchSettingsLinkTest {
    private val link = FakeWearableMessageLink().apply {
        setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, listOf(WATCH))
    }
    private val settings = FakeUserSettingsRepository()

    private fun TestScope.startLink() {
        WatchSettingsLink(link, settings, backgroundScope).start()
        runCurrent()
    }

    /** What each watch was told, in order. */
    private fun told(): List<Pair<String, WatchPhoneSettings?>> = link.sent.map { message ->
        assertThat(message.path).isEqualTo(WatchLinkPaths.SETTINGS)
        message.nodeId to WatchLinkCodec.decodeSettings(message.payload)
    }

    private suspend fun TestScope.ask(from: String) {
        link.deliver(from, WatchLinkPaths.RECORDING_REQUEST, WatchLinkCodec.encodeRecordingRequest())
        runCurrent()
    }

    @Test
    fun aNearbyWatchHearsTheSettingsAsTheAppStartsAndEachTimeOneChanges() = runTest {
        startLink()
        assertThat(told()).containsExactly(WATCH to AS_INSTALLED)

        settings.setAutoPauseEnabled(false)
        runCurrent()
        settings.setHikeRemindersEnabled(false)
        runCurrent()
        settings.setJunctionWarningsEnabled(true)
        runCurrent()
        settings.changeRegionalUnits(MILES)
        runCurrent()

        assertThat(told()).containsExactly(
            WATCH to AS_INSTALLED,
            WATCH to AS_INSTALLED.copy(autoPauseEnabled = false),
            WATCH to AS_INSTALLED.copy(autoPauseEnabled = false, junctionWarningsEnabled = true),
            WATCH to WatchPhoneSettings(false, junctionWarningsEnabled = true, DistanceUnit.IMPERIAL)
        ).inOrder()
    }

    @Test
    fun aWatchThatMissedAChangeHearsItWhenItNextAsks() = runTest {
        startLink()
        link.setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, emptyList())
        settings.setAutoPauseEnabled(false)
        runCurrent()
        link.setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, listOf(OTHER_WATCH, WATCH))
        link.clearSent()

        ask(from = WATCH)

        assertThat(told()).containsExactly(WATCH to NO_AUTO_PAUSE)
    }

    /** Also when nothing was recorded or followed meanwhile: the hiker does nothing for it. */
    @Test
    fun aWatchOutOfReachAsTheUnitChangedHearsItWhenItNextAsks() = runTest {
        startLink()
        link.setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, emptyList())
        settings.changeRegionalUnits(MILES)
        runCurrent()
        link.setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, listOf(WATCH))
        link.clearSent()

        ask(from = WATCH)

        assertThat(told()).containsExactly(WATCH to AS_INSTALLED.copy(distanceUnit = DistanceUnit.IMPERIAL))
    }

    /** The one message Play services starts the phone app for: a start tells every nearby watch too. */
    @Test
    fun aWatchThatOffersAHikeHearsTheSwitchToo() = runTest {
        startLink()
        settings.setAutoPauseEnabled(false)
        runCurrent()
        link.clearSent()

        link.deliver(WATCH, WatchLinkPaths.WALK_OFFER, ByteArray(0))
        runCurrent()

        assertThat(told()).containsExactly(WATCH to NO_AUTO_PAUSE)
    }

    /** So a trail followed without the phone goes by its switch, though the watch was out of reach before. */
    @Test
    fun aWatchThatKeepsATrailHearsTheSwitchesToo() = runTest {
        link.setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, emptyList())
        settings.setJunctionWarningsEnabled(true)
        startLink()
        assertThat(told()).isEmpty()
        link.setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, listOf(OTHER_WATCH, WATCH))

        for (path in listOf(WatchLinkPaths.TRAIL_RECEIVED, WatchLinkPaths.TRAIL_CHECK)) {
            link.clearSent()
            link.deliver(WATCH, path, ByteArray(0))
            runCurrent()

            assertThat(told()).containsExactly(WATCH to AS_INSTALLED.copy(junctionWarningsEnabled = true))
        }
    }

    @Test
    fun aNodeThatIsNotNearbyIsNotAnswered() = runTest {
        startLink()
        link.clearSent()

        ask(from = OTHER_WATCH)
        link.deliver(WATCH, WatchLinkPaths.RECORDING_REQUEST, "nope".encodeToByteArray())
        runCurrent()

        assertThat(told()).isEmpty()
    }

    private companion object {
        const val WATCH = "watch-1"
        const val OTHER_WATCH = "watch-2"
        val MILES = RegionalUnits(distance = DistanceUnit.IMPERIAL)
        val AS_INSTALLED = WatchPhoneSettings(
            autoPauseEnabled = true,
            junctionWarningsEnabled = false,
            distanceUnit = DistanceUnit.METRIC
        )
        val NO_AUTO_PAUSE = AS_INSTALLED.copy(autoPauseEnabled = false)
    }
}
