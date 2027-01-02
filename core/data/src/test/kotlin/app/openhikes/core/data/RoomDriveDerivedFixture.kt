package app.openhikes.core.data

import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeTrailBreakdowns
import app.openhikes.core.model.RouteHeightSamples
import app.openhikes.core.model.TrailBreakdown
import app.openhikes.core.model.TrailDifficulty
import app.openhikes.core.model.TrailSurface
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope

/** Stores surfaces, difficulty and heights through the repository, as opening a hike does. */
internal open class RoomDriveDerivedFixture : RoomDriveRestoreFixture() {
    protected val flat = trail.copy(route = trail.route.map { it.copy(elevationMeters = null) })

    protected suspend fun TestScope.pairedWithoutHeights(): Pair<Phone, Phone> {
        val first = phone()
        val second = phone()
        first.seed(flat)
        first.sync()
        second.sync()
        return first to second
    }

    protected fun Phone.repository(scope: TestScope) = createTestLibrary(
        db.portable,
        db.local,
        TestClock(),
        StandardTestDispatcher(scope.testScheduler),
        routeCommits
    )

    protected suspend fun Phone.storeBreakdowns(seed: Int, scope: TestScope) {
        val route = checkNotNull(read()).route.map { it.toRouteCoordinate() }
        val breakdowns = HikeTrailBreakdowns(
            surface = TrailBreakdown.fromMeters(mapOf(TrailSurface.UNMAPPED to 100.0 + seed)),
            difficulty = TrailBreakdown.fromMeters(mapOf(TrailDifficulty.UNMAPPED to 100.0 + seed))
        )
        val revision = TrailWalkRecord.routeRevision(route)
        assertThat(repository(scope).saveTrailBreakdowns(HikeId("hill"), revision, breakdowns).getOrThrow()).isTrue()
    }

    protected suspend fun Phone.fillHeights(seed: Int, scope: TestScope) {
        val route = checkNotNull(read()).route.map { it.toRouteCoordinate() }
        val samples = RouteHeightSamples(
            routePointCount = route.size,
            indexes = route.indices.toList(),
            coordinates = route,
            heights = route.indices.map { 50.0 * seed + it },
            routeRevision = TrailWalkRecord.routeRevision(route)
        )
        assertThat(repository(scope).fillHikeElevation(HikeId("hill"), samples).getOrThrow()).isTrue()
    }

    protected suspend fun Phone.trim(to: ArchivedHike) {
        val rows = to.toRestoredRows(emptyMap())
        check(hikes.updateExistingHikeWithRoute(rows.hike, rows.routeChunks))
        hikes.replaceOriginalRouteChunks("hill", rows.originalRouteChunks)
    }
}
