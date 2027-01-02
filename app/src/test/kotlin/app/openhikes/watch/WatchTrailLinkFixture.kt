package app.openhikes.watch

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.storage.LibraryStorage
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
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEdit
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.TrailJunctionRead
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WatchTrail
import app.openhikes.core.model.WatchTrailFollower
import app.openhikes.core.model.WatchTrailMessage
import app.openhikes.core.model.WatchTrailReceipt
import app.openhikes.core.model.WatchTrailSendOutcome
import app.openhikes.core.model.WatchTrailShelf
import app.openhikes.core.testing.FakeWatchTrailStampStore
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent

/**
 * The phone's [WatchTrailLink] against a fake library, junction graph, and watch, with the watch's
 * side of a trail: sending it, checking it, and what a follower still announces from a kept copy.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class WatchTrailLinkFixture {
    val link = FakeWearableMessageLink().apply {
        setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, listOf(WATCH))
    }
    val route = northRoute(longitude = 8.0)
    val hikes = FakeHikeRepository(
        listOf(
            hike("kept", "Ridge"),
            hike("edited", "Lake"),
            hike("short", "Spot", route = route.take(1))
        )
    )
    var junctionRead: suspend (RouteProfile) -> TrailJunctionRead = {
        TrailJunctionRead(listOf(TrailJunction(400.0, JunctionManeuver.KEEP_RIGHT, JunctionManeuver.KEEP_LEFT)))
    }
    val stamps = FakeWatchTrailStampStore()

    /** How far the phone's clock is from the true time. */
    var clockErrorMillis = 0L
    private lateinit var scope: TestScope

    fun start(scope: TestScope, libraryStorage: LibraryStorage = LibraryStorage.Durable): WatchTrailLink {
        this.scope = scope
        return WatchTrailLink(
            link = link,
            hikeRepository = hikes,
            junctionProvider = object : TrailJunctionProvider {
                override suspend fun junctionsAlong(
                    profile: RouteProfile,
                    earlier: List<TrailJunction>
                ): TrailJunctionRead = junctionRead(profile)
            },
            userSettingsRepository = FakeUserSettingsRepository(
                UserSettings(units = RegionalUnits(distance = DistanceUnit.IMPERIAL))
            ),
            clock = object : OpenHikesClock {
                override fun now(): Instant =
                    Instant.ofEpochMilli(BASE_EPOCH_MILLIS + scope.testScheduler.currentTime + clockErrorMillis)
            },
            stampStore = stamps,
            defaultDispatcher = StandardTestDispatcher(scope.testScheduler),
            applicationScope = scope.backgroundScope,
            libraryStorage = libraryStorage
        ).also {
            it.start()
            scope.runCurrent()
        }
    }

    fun sentTrails() = link.sentTo(WatchLinkPaths.TRAIL).map {
        checkNotNull(WatchLinkCodec.decodeTrail(it.payload))
    }

    fun sentGone(): List<String> = link.sentTo(WatchLinkPaths.TRAIL_GONE).flatMap {
        checkNotNull(WatchLinkCodec.decodeTrailsGone(it.payload))
    }

    /** Sends [hikeId] explicitly, the watch confirms it, and the trail it now keeps is returned. */
    suspend fun sendKept(sender: WatchTrailLink, hikeId: String): WatchTrailMessage {
        val sending = scope.async { sender.send(HikeId(hikeId)) }
        scope.runCurrent()
        val sent = sentTrails().single()
        val receipt = WatchLinkCodec.encodeTrailReceipt(WatchTrailReceipt.of(sent.trail))
        link.deliver(WATCH, WatchLinkPaths.TRAIL_RECEIVED, receipt)
        scope.runCurrent()
        assertThat(sending.await()).isEqualTo(WatchTrailSendOutcome.SENT)
        return sent
    }

    /**
     * A moment later, the watch asks whether its kept copies are current; only this check's answers
     * remain sent.
     */
    suspend fun check(vararg held: WatchTrailReceipt) {
        scope.advanceTimeBy(CHECK_LATER_MILLIS)
        link.clearSent()
        link.deliver(WATCH, WatchLinkPaths.TRAIL_CHECK, WatchLinkCodec.encodeTrailCheck(held.toList()))
        scope.runCurrent()
    }

    /** What a follower walking north along [longitude] announces from [hikeId] on [shelf] reloaded. */
    fun announcedAfterRestart(shelf: WatchTrailShelf, hikeId: String, longitude: Double = 8.0): List<JunctionManeuver> {
        val restored = checkNotNull(WatchTrailShelfCodec.decode(WatchTrailShelfCodec.encode(shelf)))
        return announcedManeuvers(checkNotNull(restored.trail(hikeId)), longitude)
    }

    private fun announcedManeuvers(trail: WatchTrail, longitude: Double): List<JunctionManeuver> {
        var now = BASE_EPOCH_MILLIS
        val follower = WatchTrailFollower(trail, startedAtEpochMillis = now)
        val maneuvers = mutableListOf<JunctionManeuver>()
        var meters = 0.0
        while (meters <= WALK_METERS) {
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

    fun northRoute(longitude: Double): List<RouteCoordinate> =
        (0..20).map { RouteCoordinate(46.0 + it * (100.0 / METERS_PER_DEGREE), longitude) }

    fun editedLineFor(route: List<RouteCoordinate>): EditedLine = EditedLine(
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

    private fun hike(id: String, title: String, route: List<RouteCoordinate> = this.route) = Hike(
        id = HikeId(id),
        title = title,
        distanceMeters = RouteProfile.from(route).totalDistanceMeters,
        dateEpochMillis = 0L,
        route = route
    )

    companion object {
        const val WATCH = "watch-node"
        const val BASE_EPOCH_MILLIS = 1_781_510_400_000L
        const val METERS_PER_DEGREE = 111_195.0
        private const val WALK_METERS = 1_800.0
        private const val CHECK_LATER_MILLIS = 1_000L
    }
}
