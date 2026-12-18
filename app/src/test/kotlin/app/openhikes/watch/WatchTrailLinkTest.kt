package app.openhikes.watch

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.location.TrailJunctionProvider
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.TrailJunctionRead
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WatchTrailReceipt
import app.openhikes.core.model.WatchTrailSendOutcome
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchTrailLinkTest {
    private val link = FakeWearableMessageLink().apply {
        setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, listOf(WATCH))
    }
    private val route = (0 until 50).map { RouteCoordinate(46.0 + it * 0.0005, 8.0 + (it % 3) * 0.0003) }
    private val hikes = FakeHikeRepository(
        listOf(
            hike("kept", "Ridge"),
            hike("edited", "Lake"),
            hike("short", "Spot", route = route.take(1))
        )
    )
    private val junctions = object : TrailJunctionProvider {
        override suspend fun junctionsAlong(profile: RouteProfile, earlier: List<TrailJunction>) =
            TrailJunctionRead(listOf(TrailJunction(400.0, JunctionManeuver.KEEP_RIGHT, JunctionManeuver.KEEP_LEFT)))
    }

    private fun hike(id: String, title: String, route: List<RouteCoordinate> = this.route) = Hike(
        id = HikeId(id),
        title = title,
        distanceMeters = RouteProfile.from(route).totalDistanceMeters,
        dateEpochMillis = 0L,
        route = route
    )

    private fun TestScope.started(libraryStorage: LibraryStorage = LibraryStorage.Durable): WatchTrailLink =
        WatchTrailLink(
            link = link,
            hikeRepository = hikes,
            junctionProvider = junctions,
            userSettingsRepository = FakeUserSettingsRepository(UserSettings(distanceUnit = DistanceUnit.IMPERIAL)),
            clock = object : OpenHikesClock {
                override fun now(): Instant = Instant.ofEpochMilli(BASE_EPOCH_MILLIS + testScheduler.currentTime)
            },
            defaultDispatcher = StandardTestDispatcher(testScheduler),
            applicationScope = backgroundScope,
            libraryStorage = libraryStorage
        ).also {
            it.start()
            runCurrent()
        }

    private fun sentTrails() = link.sentTo(WatchLinkPaths.TRAIL).map {
        checkNotNull(WatchLinkCodec.decodeTrail(it.payload))
    }

    @Test
    fun aSendIsReportedOnlyOnceTheWatchSaysItKeepsTheTrail() = runTest {
        val sender = started()

        val sending = async { sender.send(HikeId("kept")) }
        runCurrent()
        val sent = sentTrails().single()
        assertThat(sent.isRefresh).isFalse()
        assertThat(sent.trail.title).isEqualTo("Ridge")
        assertThat(sent.trail.junctions).hasSize(1)
        assertThat(sent.trail.distanceUnit).isEqualTo(DistanceUnit.IMPERIAL)
        assertThat(sending.isCompleted).isFalse()

        link.deliver(
            WATCH,
            WatchLinkPaths.TRAIL_RECEIVED,
            WatchLinkCodec.encodeTrailReceipt(WatchTrailReceipt.of(sent.trail))
        )
        runCurrent()

        assertThat(sending.await()).isEqualTo(WatchTrailSendOutcome.SENT)
    }

    @Test
    fun aTrailNobodyAcknowledgesReadsAsUnreached() = runTest {
        val sender = started()

        val sending = async { sender.send(HikeId("kept")) }
        runCurrent()
        // A receipt for another revision, or from a watch out of reach, does not count.
        link.deliver(
            WATCH,
            WatchLinkPaths.TRAIL_RECEIVED,
            WatchLinkCodec.encodeTrailReceipt(WatchTrailReceipt("kept", "x"))
        )
        advanceTimeBy(WatchTrailLink.RECEIPT_TIMEOUT_MILLIS + 1)

        assertThat(sending.await()).isEqualTo(WatchTrailSendOutcome.UNREACHABLE)
    }

    @Test
    fun withoutAWatchNearbyThereIsNoButtonAndNothingIsSent() = runTest {
        link.setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, emptyList())
        val sender = started()

        assertThat(sender.isWatchNearby.first()).isFalse()
        assertThat(sender.send(HikeId("kept"))).isEqualTo(WatchTrailSendOutcome.UNREACHABLE)
        assertThat(link.sent).isEmpty()
    }

    @Test
    fun aHikeWithNoLineOrGoneHasNoTrailToSend() = runTest {
        val sender = started()

        assertThat(sender.send(HikeId("short"))).isEqualTo(WatchTrailSendOutcome.NO_TRAIL)
        assertThat(sender.send(HikeId("missing"))).isEqualTo(WatchTrailSendOutcome.NO_TRAIL)
        assertThat(link.sent).isEmpty()
    }

    @Test
    fun aCheckIsAnsweredWithChangedTrailsAndHikesNoLongerHere() = runTest {
        val sender = started()
        val sending = async { sender.send(HikeId("kept")) }
        runCurrent()
        val current = sentTrails().single().trail
        advanceTimeBy(WatchTrailLink.RECEIPT_TIMEOUT_MILLIS + 1)
        sending.await()
        link.clearSent()
        hikes.renameHike(HikeId("edited"), "Lake loop")
        hikes.deleteHike(HikeId("short"))

        val held = listOf(
            WatchTrailReceipt.of(current),
            WatchTrailReceipt("edited", "an-older-revision"),
            WatchTrailReceipt("short", "r"),
            WatchTrailReceipt("never-here", "r")
        )
        link.deliver(WATCH, WatchLinkPaths.TRAIL_CHECK, WatchLinkCodec.encodeTrailCheck(held))
        runCurrent()

        val refreshed = sentTrails().single()
        assertThat(refreshed.isRefresh).isTrue()
        assertThat(refreshed.trail.hikeId).isEqualTo("edited")
        assertThat(refreshed.trail.title).isEqualTo("Lake loop")
        val gone = link.sentTo(WatchLinkPaths.TRAIL_GONE).single()
        assertThat(WatchLinkCodec.decodeTrailsGone(gone.payload)).containsExactly("short", "never-here")
    }

    /**
     * A launch whose library could not be opened finds none of the watch's trails in its empty
     * stand-in. Answered, the watch would delete every one; so it is not answered, and nothing is
     * offered or sent from a library that is gone with the launch.
     */
    @Test
    fun aLaunchOnTemporaryStorageNeitherAnswersAWatchCheckNorSendsATrail() = runTest {
        val sender = started(libraryStorage = LibraryStorage { LibraryStorageState.TEMPORARY })

        link.deliver(
            WATCH,
            WatchLinkPaths.TRAIL_CHECK,
            WatchLinkCodec.encodeTrailCheck(listOf(WatchTrailReceipt("kept", "r"), WatchTrailReceipt("elsewhere", "r")))
        )
        runCurrent()

        assertThat(sender.isWatchNearby.first()).isFalse()
        assertThat(sender.send(HikeId("kept"))).isEqualTo(WatchTrailSendOutcome.UNREACHABLE)
        assertThat(link.sent).isEmpty()
    }

    @Test
    fun aCheckFromAWatchThatIsNotNearbyIsNotAnswered() = runTest {
        started()

        link.deliver(
            "far-away",
            WatchLinkPaths.TRAIL_CHECK,
            WatchLinkCodec.encodeTrailCheck(listOf(WatchTrailReceipt("x", "r")))
        )
        runCurrent()

        assertThat(link.sent).isEmpty()
    }

    private companion object {
        const val WATCH = "watch-node"
        const val BASE_EPOCH_MILLIS = 1_781_510_400_000L
    }
}
