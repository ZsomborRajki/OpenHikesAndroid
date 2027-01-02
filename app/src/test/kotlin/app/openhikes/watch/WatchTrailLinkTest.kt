package app.openhikes.watch

import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.core.model.RouteEditOutcome
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.TrailJunctionRead
import app.openhikes.core.model.WatchTrailReceipt
import app.openhikes.core.model.WatchTrailSendOutcome
import app.openhikes.core.model.WatchTrailShelf
import app.openhikes.watch.WatchTrailLinkFixture.Companion.WATCH
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchTrailLinkTest {
    private val fixture = WatchTrailLinkFixture()
    private val link = fixture.link
    private val hikes = fixture.hikes

    @Test
    fun aSendIsReportedOnlyOnceTheWatchSaysItKeepsTheTrail() = runTest {
        val sender = fixture.start(this)

        val sending = async { sender.send(HikeId("kept")) }
        runCurrent()
        val sent = fixture.sentTrails().single()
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
        val sender = fixture.start(this)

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
        val sender = fixture.start(this)

        assertThat(sender.isWatchNearby.first()).isFalse()
        assertThat(sender.send(HikeId("kept"))).isEqualTo(WatchTrailSendOutcome.UNREACHABLE)
        assertThat(link.sent).isEmpty()
    }

    @Test
    fun aHikeWithNoLineOrGoneHasNoTrailToSend() = runTest {
        val sender = fixture.start(this)

        assertThat(sender.send(HikeId("short"))).isEqualTo(WatchTrailSendOutcome.NO_TRAIL)
        assertThat(sender.send(HikeId("missing"))).isEqualTo(WatchTrailSendOutcome.NO_TRAIL)
        assertThat(link.sent).isEmpty()
    }

    @Test
    fun aWatchThatLeavesDuringTheJunctionReadGetsNeitherTheChangedTrailNorDeletions() = runTest {
        fixture.start(this)
        fixture.junctionRead = {
            link.setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, emptyList())
            TrailJunctionRead(emptyList())
        }

        fixture.check(WatchTrailReceipt("missing", "r"), WatchTrailReceipt("edited", "old"))

        assertThat(link.nearbyPeers(WatchLinkPaths.WATCH_CAPABILITY)).isEmpty()
        assertThat(link.sent).isEmpty()
    }

    @Test
    fun aCheckIsAnsweredWithChangedTrailsAndHikesNoLongerHere() = runTest {
        val sender = fixture.start(this)
        val sending = async { sender.send(HikeId("kept")) }
        runCurrent()
        val current = fixture.sentTrails().single().trail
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

        val refreshed = fixture.sentTrails().single()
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
        val sender = fixture.start(this, libraryStorage = LibraryStorage { LibraryStorageState.TEMPORARY })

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
        fixture.start(this)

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
        fixture.junctionRead = { TrailJunctionRead(listOf(firstFork, secondFork), isPartial = false, hasGraph = true) }
        val sender = fixture.start(this)
        val initial = fixture.sendKept(sender, "kept").trail
        var shelf = WatchTrailShelf().accept(initial, nowEpochMillis = 1_000L).first
        val bothForks = listOf(JunctionManeuver.KEEP_RIGHT, JunctionManeuver.TURN_LEFT)
        assertThat(fixture.announcedAfterRestart(shelf, "kept")).containsExactlyElementsIn(bothForks).inOrder()

        val incompleteReads = listOf<suspend (RouteProfile) -> TrailJunctionRead>(
            // Prompt, with only the first of two routing areas readable.
            { TrailJunctionRead(listOf(firstFork), isPartial = true, hasGraph = true) },
            // Prompt, with no graph at all.
            { TrailJunctionRead(emptyList(), isPartial = false, hasGraph = false) },
            // Too slow to answer.
            {
                delay(WatchTrailLink.JUNCTION_READ_TIMEOUT_MILLIS + 1_000L)
                TrailJunctionRead(emptyList(), isPartial = false, hasGraph = true)
            }
        )
        for (read in incompleteReads) {
            fixture.junctionRead = read
            fixture.check(WatchTrailReceipt.of(initial))
            advanceTimeBy(WatchTrailLink.JUNCTION_READ_TIMEOUT_MILLIS + 1L)
            runCurrent()
            assertThat(fixture.sentTrails()).isEmpty()
            assertThat(fixture.sentGone()).isEmpty()
            assertThat(fixture.announcedAfterRestart(shelf, "kept")).containsExactlyElementsIn(bothForks).inOrder()
        }

        // A later complete read that genuinely found no junctions replaces the kept copy.
        fixture.junctionRead = { TrailJunctionRead(emptyList(), isPartial = false, hasGraph = true) }
        fixture.check(WatchTrailReceipt.of(initial))
        val refreshed = fixture.sentTrails().single()
        assertThat(refreshed.isRefresh).isTrue()
        assertThat(refreshed.trail.junctions).isEmpty()
        shelf = shelf.accept(refreshed.trail, nowEpochMillis = 5_000L, isRefresh = true).first
        assertThat(fixture.announcedAfterRestart(shelf, "kept")).isEmpty()
    }

    @Test
    fun aHikeDeletedWhileItsJunctionsTimeOutIsReportedGone() = runTest {
        val sender = fixture.start(this)
        val kept = fixture.sendKept(sender, "kept").trail
        fixture.junctionRead = {
            delay(WatchTrailLink.JUNCTION_READ_TIMEOUT_MILLIS + 1_000L)
            TrailJunctionRead(emptyList())
        }

        fixture.check(WatchTrailReceipt.of(kept))
        hikes.deleteHike(HikeId("kept"))
        advanceTimeBy(WatchTrailLink.JUNCTION_READ_TIMEOUT_MILLIS + 1L)
        runCurrent()

        assertThat(fixture.sentTrails()).isEmpty()
        assertThat(fixture.sentGone()).containsExactly("kept")
    }

    @Test
    fun aChangedLineNeverGetsOldDirectionsAndRefreshesOnceComplete() = runTest {
        val oldFork = TrailJunction(500.0, JunctionManeuver.KEEP_RIGHT, JunctionManeuver.KEEP_LEFT)
        val newFork = TrailJunction(900.0, JunctionManeuver.SHARP_RIGHT, JunctionManeuver.SHARP_LEFT)
        fixture.junctionRead = { TrailJunctionRead(listOf(oldFork), isPartial = false, hasGraph = true) }
        val sender = fixture.start(this)
        val initial = fixture.sendKept(sender, "edited").trail
        var shelf = WatchTrailShelf().accept(initial, nowEpochMillis = 1_000L).first
        val newRoute = fixture.northRoute(longitude = 8.02)
        val editOutcome = hikes.applyRouteEdit(HikeId("edited"), fixture.route, fixture.editedLineFor(newRoute))
        assertThat(editOutcome).isInstanceOf(RouteEditOutcome.Saved::class.java)

        // While the graph is partial, no refresh goes out so old directions are never attached to the new line.
        fixture.junctionRead = { TrailJunctionRead(emptyList(), isPartial = true, hasGraph = true) }
        fixture.check(WatchTrailReceipt.of(initial))
        assertThat(fixture.sentTrails()).isEmpty()
        assertThat(fixture.announcedAfterRestart(shelf, "edited")).containsExactly(JunctionManeuver.KEEP_RIGHT)

        // Once a complete read succeeds for the new line, the watch receives the new line and its own junctions.
        fixture.junctionRead = { TrailJunctionRead(listOf(newFork), isPartial = false, hasGraph = true) }
        fixture.check(WatchTrailReceipt.of(initial))
        val refreshed = fixture.sentTrails().single()
        assertThat(refreshed.isRefresh).isTrue()
        assertThat(refreshed.trail.points.first().longitude).isWithin(0.0001).of(8.02)

        shelf = shelf.accept(refreshed.trail, nowEpochMillis = 5_000L, isRefresh = true).first
        assertThat(fixture.announcedAfterRestart(shelf, "edited", longitude = 8.02))
            .containsExactly(JunctionManeuver.SHARP_RIGHT)
    }

    @Test
    fun firstSendWorksWithoutAGraphAndGoneTrailsStillDeleteWithoutAGraph() = runTest {
        fixture.junctionRead = { TrailJunctionRead(emptyList(), isPartial = false, hasGraph = false) }
        val sender = fixture.start(this)

        val sent = fixture.sendKept(sender, "kept")
        assertThat(sent.isRefresh).isFalse()
        assertThat(sent.trail.junctions).isEmpty()

        hikes.deleteHike(HikeId("edited"))
        fixture.check(WatchTrailReceipt.of(sent.trail), WatchTrailReceipt("edited", "old-rev"))

        assertThat(fixture.sentTrails()).isEmpty()
        assertThat(fixture.sentGone()).containsExactly("edited")
    }

    /** The clock was an hour ahead for the first send and set right before the app started again. */
    @Test
    fun aTrailSentAfterTheClockWasPutBackIsNewerThanTheCopyBeforeAlsoAfterARestart() = runTest {
        fixture.clockErrorMillis = HOUR_MILLIS
        val first = fixture.sendKept(fixture.start(this), "kept").trail
        assertThat(first.sentAtEpochMillis).isEqualTo(WatchTrailLinkFixture.BASE_EPOCH_MILLIS + HOUR_MILLIS)

        fixture.clockErrorMillis = 0L
        link.clearSent()
        val restarted = fixture.start(this)
        val second = fixture.sendKept(restarted, "kept").trail
        link.clearSent()
        val third = fixture.sendKept(restarted, "edited").trail

        assertThat(second.sentAtEpochMillis).isEqualTo(first.sentAtEpochMillis + 1L)
        assertThat(third.sentAtEpochMillis).isEqualTo(second.sentAtEpochMillis + 1L)
    }

    @Test
    fun aRefreshAfterTheClockWasPutBackIsNewerThanTheCopyTheWatchHolds() = runTest {
        fixture.clockErrorMillis = HOUR_MILLIS
        val held = fixture.sendKept(fixture.start(this), "kept").trail
        val shelf = WatchTrailShelf().accept(held, nowEpochMillis = 1_000L).first

        fixture.clockErrorMillis = 0L
        hikes.renameHike(HikeId("kept"), "Ridge and back")
        fixture.check(WatchTrailReceipt.of(held))

        val refreshed = fixture.sentTrails().single().trail
        val kept = shelf.accept(refreshed, nowEpochMillis = 2_000L, isRefresh = true).first
        assertThat(kept.trail("kept")?.title).isEqualTo("Ridge and back")
    }

    @Test
    fun trailsSentAtTheSameMomentGetDifferentStamps() = runTest {
        val sender = fixture.start(this)

        val sending = listOf("kept", "edited", "kept").map { async { sender.send(HikeId(it)) } }
        runCurrent()

        val stamps = fixture.sentTrails().map { it.trail.sentAtEpochMillis }
        assertThat(stamps).hasSize(3)
        assertThat(stamps).containsNoDuplicates()
        sending.forEach { it.cancel() }
    }

    /** A true clock takes over again from a stamp there is nothing after. */
    @Test
    fun aStampFarAheadIsCountedUpFromAndTheLastOfAllStartsAnew() = runTest {
        val sender = fixture.start(this)
        val farAhead = WatchTrailLinkFixture.BASE_EPOCH_MILLIS * 100L
        fixture.stamps.last = farAhead
        assertThat(fixture.sendKept(sender, "kept").trail.sentAtEpochMillis).isEqualTo(farAhead + 1L)

        fixture.stamps.last = Long.MAX_VALUE
        link.clearSent()
        assertThat(fixture.sendKept(fixture.start(this), "kept").trail.sentAtEpochMillis)
            .isEqualTo(WatchTrailLinkFixture.BASE_EPOCH_MILLIS + testScheduler.currentTime)
    }

    @Test
    fun aStampThatCannotBeKeptStillSendsTheTrailAndRisesWhileTheAppRuns() = runTest {
        fixture.stamps.fails = true
        val sender = fixture.start(this)
        val first = fixture.sendKept(sender, "kept").trail

        fixture.clockErrorMillis = -HOUR_MILLIS
        link.clearSent()
        val second = fixture.sendKept(sender, "kept").trail

        assertThat(second.sentAtEpochMillis).isGreaterThan(first.sentAtEpochMillis)
    }

    private companion object {
        const val HOUR_MILLIS = 3_600_000L
    }
}
