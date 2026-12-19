package app.openhikes.watch

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WatchTrailShelfCodec
import app.openhikes.core.location.TrailJunctionProvider
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.EditedLine
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEdit
import app.openhikes.core.model.RouteEditOutcome
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.TrailJunctionRead
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WatchTrail
import app.openhikes.core.model.WatchTrailFollower
import app.openhikes.core.model.WatchTrailReceipt
import app.openhikes.core.model.WatchTrailSendOutcome
import app.openhikes.core.model.WatchTrailShelf
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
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
    private val route = northRoute(longitude = 8.0)
    private val hikes = FakeHikeRepository(
        listOf(
            hike("kept", "Ridge"),
            hike("edited", "Lake"),
            hike("short", "Spot", route = route.take(1))
        )
    )
    private var junctionRead: suspend (RouteProfile) -> TrailJunctionRead = {
        TrailJunctionRead(listOf(TrailJunction(400.0, JunctionManeuver.KEEP_RIGHT, JunctionManeuver.KEEP_LEFT)))
    }
    private val junctions = object : TrailJunctionProvider {
        override suspend fun junctionsAlong(profile: RouteProfile, earlier: List<TrailJunction>): TrailJunctionRead =
            junctionRead(profile)
    }

    private fun northRoute(longitude: Double): List<RouteCoordinate> =
        (0..20).map { RouteCoordinate(46.0 + it * (100.0 / METERS_PER_DEGREE), longitude) }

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

    @Test
    fun refreshKeepsCompleteJunctionsAcrossPartialNoGraphAndTimeoutUntilALaterCompleteRead() = runTest {
        val firstFork = TrailJunction(500.0, JunctionManeuver.KEEP_RIGHT, JunctionManeuver.KEEP_LEFT)
        val secondFork = TrailJunction(1_300.0, JunctionManeuver.TURN_LEFT, JunctionManeuver.TURN_RIGHT)
        junctionRead = { TrailJunctionRead(listOf(firstFork, secondFork), isPartial = false, hasGraph = true) }
        val sender = started()

        val sending = async { sender.send(HikeId("kept")) }
        runCurrent()
        val initial = sentTrails().single()
        link.deliver(
            WATCH,
            WatchLinkPaths.TRAIL_RECEIVED,
            WatchLinkCodec.encodeTrailReceipt(WatchTrailReceipt.of(initial.trail))
        )
        runCurrent()
        assertThat(sending.await()).isEqualTo(WatchTrailSendOutcome.SENT)

        var shelf = WatchTrailShelf().accept(initial.trail, nowEpochMillis = 1_000L).first
        assertThat(announcedAfterRestart(shelf, "kept", longitude = 8.0))
            .containsExactly(JunctionManeuver.KEEP_RIGHT, JunctionManeuver.TURN_LEFT)
            .inOrder()

        // Prompt partial read (e.g. only the first of two routing areas available): must not downgrade.
        advanceTimeBy(1_000L)
        link.clearSent()
        junctionRead = { TrailJunctionRead(listOf(firstFork), isPartial = true, hasGraph = true) }
        link.deliver(
            WATCH,
            WatchLinkPaths.TRAIL_CHECK,
            WatchLinkCodec.encodeTrailCheck(listOf(WatchTrailReceipt.of(shelf.trail("kept")!!)))
        )
        runCurrent()
        assertThat(sentTrails()).isEmpty()
        assertThat(link.sentTo(WatchLinkPaths.TRAIL_GONE)).isEmpty()
        assertThat(announcedAfterRestart(shelf, "kept", longitude = 8.0))
            .containsExactly(JunctionManeuver.KEEP_RIGHT, JunctionManeuver.TURN_LEFT)
            .inOrder()

        // Prompt no-graph answer: must not downgrade.
        advanceTimeBy(1_000L)
        link.clearSent()
        junctionRead = { TrailJunctionRead(emptyList(), isPartial = false, hasGraph = false) }
        link.deliver(
            WATCH,
            WatchLinkPaths.TRAIL_CHECK,
            WatchLinkCodec.encodeTrailCheck(listOf(WatchTrailReceipt.of(shelf.trail("kept")!!)))
        )
        runCurrent()
        assertThat(sentTrails()).isEmpty()
        assertThat(link.sentTo(WatchLinkPaths.TRAIL_GONE)).isEmpty()
        assertThat(announcedAfterRestart(shelf, "kept", longitude = 8.0))
            .containsExactly(JunctionManeuver.KEEP_RIGHT, JunctionManeuver.TURN_LEFT)
            .inOrder()

        // Timeout: must not downgrade.
        advanceTimeBy(1_000L)
        link.clearSent()
        junctionRead = {
            delay(WatchTrailLink.JUNCTION_READ_TIMEOUT_MILLIS + 1_000L)
            TrailJunctionRead(emptyList(), isPartial = false, hasGraph = true)
        }
        link.deliver(
            WATCH,
            WatchLinkPaths.TRAIL_CHECK,
            WatchLinkCodec.encodeTrailCheck(listOf(WatchTrailReceipt.of(shelf.trail("kept")!!)))
        )
        advanceTimeBy(WatchTrailLink.JUNCTION_READ_TIMEOUT_MILLIS + 1L)
        runCurrent()
        assertThat(sentTrails()).isEmpty()
        assertThat(link.sentTo(WatchLinkPaths.TRAIL_GONE)).isEmpty()
        assertThat(announcedAfterRestart(shelf, "kept", longitude = 8.0))
            .containsExactly(JunctionManeuver.KEEP_RIGHT, JunctionManeuver.TURN_LEFT)
            .inOrder()

        // Later complete read that genuinely found no junctions: replaces the kept copy.
        advanceTimeBy(1_000L)
        link.clearSent()
        junctionRead = { TrailJunctionRead(emptyList(), isPartial = false, hasGraph = true) }
        link.deliver(
            WATCH,
            WatchLinkPaths.TRAIL_CHECK,
            WatchLinkCodec.encodeTrailCheck(listOf(WatchTrailReceipt.of(shelf.trail("kept")!!)))
        )
        runCurrent()
        val refreshed = sentTrails().single()
        assertThat(refreshed.isRefresh).isTrue()
        assertThat(refreshed.trail.junctions).isEmpty()

        shelf = shelf.accept(refreshed.trail, nowEpochMillis = 5_000L, isRefresh = true).first
        assertThat(announcedAfterRestart(shelf, "kept", longitude = 8.0)).isEmpty()
    }

    @Test
    fun aChangedLineNeverGetsOldDirectionsAndRefreshesOnceComplete() = runTest {
        val oldFork = TrailJunction(500.0, JunctionManeuver.KEEP_RIGHT, JunctionManeuver.KEEP_LEFT)
        val newFork = TrailJunction(900.0, JunctionManeuver.SHARP_RIGHT, JunctionManeuver.SHARP_LEFT)
        junctionRead = { TrailJunctionRead(listOf(oldFork), isPartial = false, hasGraph = true) }
        val sender = started()

        val sending = async { sender.send(HikeId("edited")) }
        runCurrent()
        val initial = sentTrails().single()
        link.deliver(
            WATCH,
            WatchLinkPaths.TRAIL_RECEIVED,
            WatchLinkCodec.encodeTrailReceipt(WatchTrailReceipt.of(initial.trail))
        )
        runCurrent()
        assertThat(sending.await()).isEqualTo(WatchTrailSendOutcome.SENT)

        var shelf = WatchTrailShelf().accept(initial.trail, nowEpochMillis = 1_000L).first
        val newRoute = northRoute(longitude = 8.02)
        val editOutcome = hikes.applyRouteEdit(HikeId("edited"), route, editedLineFor(newRoute))
        assertThat(editOutcome).isInstanceOf(RouteEditOutcome.Saved::class.java)

        // While the graph is partial, no refresh goes out so old directions are never attached to the new line.
        advanceTimeBy(1_000L)
        link.clearSent()
        junctionRead = { TrailJunctionRead(emptyList(), isPartial = true, hasGraph = true) }
        link.deliver(
            WATCH,
            WatchLinkPaths.TRAIL_CHECK,
            WatchLinkCodec.encodeTrailCheck(listOf(WatchTrailReceipt.of(shelf.trail("edited")!!)))
        )
        runCurrent()
        assertThat(sentTrails()).isEmpty()
        assertThat(announcedAfterRestart(shelf, "edited", longitude = 8.0))
            .containsExactly(JunctionManeuver.KEEP_RIGHT)

        // Once a complete read succeeds for the new line, the watch receives the new line and its own junctions.
        advanceTimeBy(1_000L)
        link.clearSent()
        junctionRead = { TrailJunctionRead(listOf(newFork), isPartial = false, hasGraph = true) }
        link.deliver(
            WATCH,
            WatchLinkPaths.TRAIL_CHECK,
            WatchLinkCodec.encodeTrailCheck(listOf(WatchTrailReceipt.of(shelf.trail("edited")!!)))
        )
        runCurrent()
        val refreshed = sentTrails().single()
        assertThat(refreshed.isRefresh).isTrue()
        assertThat(refreshed.trail.points.first().longitude).isWithin(0.0001).of(8.02)

        shelf = shelf.accept(refreshed.trail, nowEpochMillis = 5_000L, isRefresh = true).first
        assertThat(announcedAfterRestart(shelf, "edited", longitude = 8.02))
            .containsExactly(JunctionManeuver.SHARP_RIGHT)
    }

    @Test
    fun firstSendWorksWithoutAGraphAndGoneTrailsStillDeleteWithoutAGraph() = runTest {
        junctionRead = { TrailJunctionRead(emptyList(), isPartial = false, hasGraph = false) }
        val sender = started()

        val sending = async { sender.send(HikeId("kept")) }
        runCurrent()
        val sent = sentTrails().single()
        assertThat(sent.isRefresh).isFalse()
        assertThat(sent.trail.junctions).isEmpty()
        link.deliver(
            WATCH,
            WatchLinkPaths.TRAIL_RECEIVED,
            WatchLinkCodec.encodeTrailReceipt(WatchTrailReceipt.of(sent.trail))
        )
        runCurrent()
        assertThat(sending.await()).isEqualTo(WatchTrailSendOutcome.SENT)

        link.clearSent()
        hikes.deleteHike(HikeId("edited"))
        link.deliver(
            WATCH,
            WatchLinkPaths.TRAIL_CHECK,
            WatchLinkCodec.encodeTrailCheck(
                listOf(
                    WatchTrailReceipt.of(sent.trail),
                    WatchTrailReceipt("edited", "old-rev")
                )
            )
        )
        runCurrent()

        assertThat(sentTrails()).isEmpty()
        val gone = link.sentTo(WatchLinkPaths.TRAIL_GONE).single()
        assertThat(WatchLinkCodec.decodeTrailsGone(gone.payload)).containsExactly("edited")
    }

    private fun announcedAfterRestart(
        shelf: WatchTrailShelf,
        hikeId: String,
        longitude: Double
    ): List<JunctionManeuver> {
        val restored = checkNotNull(WatchTrailShelfCodec.decode(WatchTrailShelfCodec.encode(shelf)))
        val trail = checkNotNull(restored.trail(hikeId))
        return announcedManeuvers(trail, longitude)
    }

    private fun announcedManeuvers(trail: WatchTrail, longitude: Double): List<JunctionManeuver> {
        var now = BASE_EPOCH_MILLIS
        val follower = WatchTrailFollower(trail, startedAtEpochMillis = now)
        val maneuvers = mutableListOf<JunctionManeuver>()
        var meters = 0.0
        while (meters <= 1_800.0) {
            now += 10_000L
            val fix = LocationFix(
                latitude = 46.0 + meters / METERS_PER_DEGREE,
                longitude = longitude,
                timestampEpochMillis = now,
                horizontalAccuracyMeters = 5.0,
                courseDegrees = 0.0,
                speedMps = 1.4
            )
            follower.onFix(fix, now, junctionWarningsEnabled = true)?.maneuver?.let(maneuvers::add)
            meters += 10.0
        }
        return maneuvers.distinct()
    }

    private fun editedLineFor(route: List<RouteCoordinate>): EditedLine = EditedLine(
        route = route,
        lengthMeters = RouteGeometry.routeLengthMeters(route),
        removedMeters = 0.0,
        removedSeconds = 0.0,
        revision = TrailWalkRecord.routeRevision(route),
        start = EditedLine.ClockEnd.Unchanged,
        end = EditedLine.ClockEnd.Unchanged,
        cuts = EditedLine.Cuts(range = null),
        steps = emptyList(),
        notOnFoot = RouteEdit.NotOnFoot(isChecked = true)
    )

    private companion object {
        const val WATCH = "watch-node"
        const val BASE_EPOCH_MILLIS = 1_781_510_400_000L
        const val METERS_PER_DEGREE = 111_195.0
    }
}
