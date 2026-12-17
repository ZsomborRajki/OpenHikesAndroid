package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TrailMatcherTest {
    private val reviewableTrace = listOf(
        GeoCoordinate(latitude = 47.71840, longitude = 12.83180),
        GeoCoordinate(latitude = 47.71860, longitude = 12.83180),
        GeoCoordinate(latitude = 47.71880, longitude = 12.83180)
    )

    private val ridgeGraph = TrailGraph(
        nodes = listOf(
            TrailGraphNode(1, 47.71835, 12.83170),
            TrailGraphNode(2, 47.71890, 12.83170)
        ),
        edges = listOf(
            TrailGraphEdge(
                id = TrailGraphEdgeId(10, 0),
                fromNodeId = 1,
                toNodeId = 2,
                lengthMeters = 61.157,
                name = "Thumsee Ridge Path"
            )
        )
    )

    @Test
    fun confidentSnapMovesPointsOntoMappedPathAndReportsTrailContext() {
        val baseMillis = 1_780_000_000_000L
        val points = reviewableTrace.mapIndexed { idx, coord ->
            RecordingPoint(
                latitude = coord.latitude,
                longitude = coord.longitude,
                timestampEpochMillis = baseMillis + idx * 10_000L,
                horizontalAccuracyMeters = 5.0,
                elevationMeters = 540.0 + idx * 3.0,
                flags = RecordingPointFlags.NONE
            )
        }

        val result = TrailMatcher.match(points = points, graph = ridgeGraph)

        assertThat(result.didMoveRoute).isTrue()
        assertThat(result.matchedLegCount).isEqualTo(2)
        assertThat(result.ambiguousLegCount).isEqualTo(0)
        assertThat(result.matchedTrailName).isEqualTo("Thumsee Ridge Path")
        assertThat(result.currentTrail?.name).isEqualTo("Thumsee Ridge Path")
        assertThat(result.legs).hasSize(2)
        assertThat(result.legs.all { it.unobservedDurationSeconds == null && it.alternatives.isEmpty() }).isTrue()
        for (point in result.points) {
            assertThat(point.longitude).isWithin(1e-5).of(12.8317)
        }
        assertThat(result.points.first().timestampEpochMillis).isEqualTo(baseMillis)
        assertThat(result.points.last().timestampEpochMillis).isEqualTo(baseMillis + 20_000L)
        assertThat(result.points.first().elevationMeters).isEqualTo(540.0)
    }

    @Test
    fun offTrailPointsAbstainWithoutMovingRoute() {
        val baseMillis = 1_780_000_000_000L
        val offTrail = listOf(
            RecordingPoint(47.7100, 12.8400, baseMillis, 5.0, 520.0),
            RecordingPoint(47.7105, 12.8400, baseMillis + 15_000L, 5.0, 525.0),
            RecordingPoint(47.7110, 12.8400, baseMillis + 30_000L, 5.0, 530.0)
        )

        val result = TrailMatcher.match(points = offTrail, graph = ridgeGraph)

        assertThat(result.didMoveRoute).isFalse()
        assertThat(result.matchedTrailName).isNull()
        assertThat(result.currentTrail).isNull()
        assertThat(result.points).hasSize(3)
        assertThat(result.points.map { it.coordinate }).isEqualTo(offTrail.map { it.coordinate })
    }

    @Test
    fun pauseBoundarySeparatesRunsWithoutBridging() {
        val baseMillis = 1_780_000_000_000L
        val points = listOf(
            RecordingPoint(47.71840, 12.83180, baseMillis, 5.0, 540.0),
            RecordingPoint(47.71855, 12.83180, baseMillis + 10_000L, 5.0, 542.0),
            RecordingPoint(
                latitude = 47.71870,
                longitude = 12.83180,
                timestampEpochMillis = baseMillis + 120_000L,
                horizontalAccuracyMeters = 5.0,
                elevationMeters = 546.0,
                flags = RecordingPointFlags.RESUMED
            ),
            RecordingPoint(47.71885, 12.83180, baseMillis + 130_000L, 5.0, 548.0)
        )

        val result = TrailMatcher.match(points = points, graph = ridgeGraph)

        assertThat(result.didMoveRoute).isTrue()
        assertThat(result.matchedLegCount).isEqualTo(2)
        assertThat(result.points.count { (it.flags and RecordingPointFlags.RESUMED) != 0 }).isEqualTo(1)
    }

    @Test
    fun sparseTwoBranchDiamondIsAmbiguousUntilDistanceEvidenceResolvesIt() {
        val diamond = buildDiamondGraph()
        val baseMillis = 1_780_000_000_000L
        val sparsePoints = listOf(
            RecordingPoint(47.71800, 12.83170, baseMillis, 5.0, 540.0),
            RecordingPoint(47.71960, 12.83170, baseMillis + 130_000L, 5.0, 555.0)
        )
        assertThat(TrailMatcher.needsDistanceEvidence(sparsePoints[0], sparsePoints[1])).isTrue()

        val withoutEvidence = TrailMatcher.match(points = sparsePoints, graph = diamond)
        assertThat(withoutEvidence.legs).hasSize(1)
        assertThat(withoutEvidence.ambiguousLegCount).isEqualTo(1)
        assertThat(withoutEvidence.ambiguities).hasSize(1)
        assertThat(withoutEvidence.legs.single().alternatives.size).isAtLeast(2)

        val eastLength = RouteGeometry.routeLengthMeters(
            listOf(
                RouteCoordinate(47.71800, 12.83170),
                RouteCoordinate(47.71880, 12.83270),
                RouteCoordinate(47.71960, 12.83170)
            )
        )
        val resolved = TrailMatcher.match(
            points = sparsePoints,
            graph = diamond,
            gapDistances = mapOf(1 to GapDistanceEvidence.exact(eastLength + 40.0))
        )
        assertThat(resolved.legs).hasSize(1)
        assertThat(resolved.points.size).isAtLeast(2)
    }

    @Test
    fun unobservedGapFlagsGapAndBridgesAlongGraphWhenReachable() {
        val baseMillis = 1_780_000_000_000L
        val south = RecordingPoint(47.71800, 12.83170, baseMillis, 5.0, 540.0)
        val north = RecordingPoint(47.72250, 12.83170, baseMillis + 320_000L, 5.0, 580.0)
        assertThat(TrailMatcher.isGap(south, north)).isTrue()

        val bridged = TrailMatcher.match(points = listOf(south, north), graph = buildConnectedGapGraph())
        assertThat(bridged.legs).hasSize(1)
        assertThat(bridged.legs.single().unobservedDurationSeconds).isWithin(1.0).of(320.0)
        assertThat(bridged.legs.single().isBridged).isTrue()
        assertThat(bridged.currentTrail?.surface).isEqualTo(TrailSurface.GRAVEL)
        assertThat(bridged.currentTrail?.difficulty).isEqualTo(TrailDifficulty.MOUNTAIN_HIKING)

        val disconnected = TrailMatcher.match(points = listOf(south, north), graph = buildDisconnectedGapGraph())
        assertThat(disconnected.legs.single().unobservedDurationSeconds).isWithin(1.0).of(320.0)
        assertThat(disconnected.legs.single().isBridged).isFalse()
        assertThat(disconnected.legs.single().isInferred).isTrue()
    }

    @Test
    fun noisyFixesNearEdgeEndpointDoNotCreateOutAndBackSpur() {
        val baseMillis = 1_780_000_000_000L
        val south = GeoCoordinate(47.71800, 12.83170)
        val north = GeoCoordinate(47.71890, 12.83170)
        val straightGraph = TrailGraph(
            nodes = listOf(
                TrailGraphNode(1, south.latitude, south.longitude),
                TrailGraphNode(2, north.latitude, north.longitude)
            ),
            edges = listOf(
                TrailGraphEdge(
                    id = TrailGraphEdgeId(20, 0),
                    fromNodeId = 1,
                    toNodeId = 2,
                    lengthMeters = RouteGeometry.distanceMeters(south, north),
                    name = "Straight Ridge"
                )
            )
        )
        // Both fixes project ~8 m before Node 2, with ~18 m lateral GPS scatter across the edge.
        val fixes = listOf(
            RecordingPoint(47.71883, 12.83182, baseMillis, 5.0, 540.0),
            RecordingPoint(47.71883, 12.83158, baseMillis + 10_000L, 5.0, 540.0)
        )

        val result = TrailMatcher.match(points = fixes, graph = straightGraph)

        val lengthMeters = RouteGeometry.lengthMeters(result.points.map { it.coordinate })
        assertThat(lengthMeters).isLessThan(1.0)
        assertThat(result.points.none { RouteGeometry.distanceMeters(it.coordinate, north) < 1.0 }).isTrue()
    }

    @Test
    fun trailToUnbridgedGapJoinKeepsSingleSharedFixWithoutZeroDurationConnector() {
        val baseMillis = 1_780_000_000_000L
        val fixes = listOf(
            RecordingPoint(47.71840, 12.83180, baseMillis, 5.0, 540.0),
            RecordingPoint(47.71860, 12.83180, baseMillis + 10_000L, 5.0, 542.0),
            RecordingPoint(47.72350, 12.83180, baseMillis + 1_000_000L, 5.0, 580.0)
        )

        val prepared = (
            RecordingPreparation.prepareForSave(
                points = fixes,
                startedAtEpochMillis = baseMillis,
                graph = ridgeGraph
            ) as RecordingPreparationResult.Success
            ).prepared

        assertThat(prepared.route).hasSize(3)
        assertThat(prepared.route.map { it.timestampEpochMillis }).containsExactly(
            baseMillis,
            baseMillis + 10_000L,
            baseMillis + 1_000_000L
        ).inOrder()

        val assembly = requireNotNull(prepared.assembly)
        assertThat(assembly.checks).hasSize(2)
        assertThat(assembly.line(saved = prepared.route, raw = prepared.rawRoute).route).isEqualTo(prepared.route)

        val allGps = assembly.copy(
            checks = assembly.checks.map { it.copy(choice = RouteCheck.Choice.Gps) }
        )
        val rebuiltGps = allGps.line(saved = prepared.route, raw = prepared.rawRoute)
        assertThat(rebuiltGps.route).hasSize(3)
        assertThat(rebuiltGps.route.map { it.timestampEpochMillis }).containsExactly(
            baseMillis,
            baseMillis + 10_000L,
            baseMillis + 1_000_000L
        ).inOrder()
        assertThat(rebuiltGps.route.map { it.coordinate }).isEqualTo(prepared.rawRoute.map { it.coordinate })
    }

    @Test
    fun pauseJoinMatchesStopResolutionAndLetsPostPauseStretchOwnResumedFlags() {
        val baseMillis = 1_780_000_000_000L
        val fixes = listOf(
            RecordingPoint(
                47.71840,
                12.83180,
                baseMillis,
                5.0,
                540.0,
                flags = RecordingPointFlags.NON_PEDESTRIAN
            ),
            RecordingPoint(
                47.71850,
                12.83180,
                baseMillis + 10_000L,
                5.0,
                542.0,
                flags = RecordingPointFlags.NON_PEDESTRIAN
            ),
            RecordingPoint(47.71875, 12.83180, baseMillis + 120_000L, 5.0, 546.0, flags = RecordingPointFlags.RESUMED),
            RecordingPoint(47.71885, 12.83180, baseMillis + 130_000L, 5.0, 548.0)
        )

        val match = TrailMatcher.match(points = fixes, graph = ridgeGraph)
        val defaults = RouteReviewSection.defaultLegChoices(RouteReviewSection.sections(match))
        assertThat(match.points).isEqualTo(match.points(resolving = defaults))
        assertThat(match.points[2].hasFlag(RecordingPointFlags.RESUMED)).isTrue()
        assertThat(match.points[2].hasFlag(RecordingPointFlags.NON_PEDESTRIAN)).isFalse()

        val gpsAfter = match.points(resolving = defaults + (2 to TrailRouteChoice.Gps))
        assertThat(gpsAfter.map { it.longitude }).containsExactly(12.8317, 12.8317, 12.8318, 12.8318).inOrder()
        assertThat(gpsAfter.count { it.hasFlag(RecordingPointFlags.RESUMED) }).isEqualTo(1)
        assertThat(gpsAfter[2].hasFlag(RecordingPointFlags.RESUMED)).isTrue()
        assertThat(gpsAfter[2].hasFlag(RecordingPointFlags.NON_PEDESTRIAN)).isFalse()
    }

    private fun buildConnectedGapGraph(): TrailGraph = TrailGraph(
        nodes = listOf(
            TrailGraphNode(1, 47.71800, 12.83170),
            TrailGraphNode(2, 47.72025, 12.83220),
            TrailGraphNode(3, 47.72250, 12.83170)
        ),
        edges = listOf(
            TrailGraphEdge(
                id = TrailGraphEdgeId(100, 0),
                fromNodeId = 1,
                toNodeId = 2,
                lengthMeters = RouteGeometry.distanceMeters(
                    GeoCoordinate(47.71800, 12.83170),
                    GeoCoordinate(47.72025, 12.83220)
                ),
                name = "Ridge Connector",
                highway = "path",
                surface = "gravel",
                sacScale = "mountain_hiking"
            ),
            TrailGraphEdge(
                id = TrailGraphEdgeId(100, 1),
                fromNodeId = 2,
                toNodeId = 3,
                lengthMeters = RouteGeometry.distanceMeters(
                    GeoCoordinate(47.72025, 12.83220),
                    GeoCoordinate(47.72250, 12.83170)
                ),
                name = "Ridge Connector",
                highway = "path",
                surface = "gravel",
                sacScale = "mountain_hiking"
            )
        )
    )

    private fun buildDisconnectedGapGraph(): TrailGraph = TrailGraph(
        nodes = listOf(
            TrailGraphNode(1, 47.71790, 12.83170),
            TrailGraphNode(2, 47.71810, 12.83170),
            TrailGraphNode(3, 47.72240, 12.83170),
            TrailGraphNode(4, 47.72260, 12.83170)
        ),
        edges = listOf(
            TrailGraphEdge(TrailGraphEdgeId(1, 0), 1, 2, 22.0, name = "South Trail"),
            TrailGraphEdge(TrailGraphEdgeId(2, 0), 3, 4, 22.0, name = "North Trail")
        )
    )

    private fun buildDiamondGraph(): TrailGraph {
        val south = GeoCoordinate(47.71800, 12.83170)
        val westMid = GeoCoordinate(47.71880, 12.83080)
        val eastMid = GeoCoordinate(47.71880, 12.83270)
        val north = GeoCoordinate(47.71960, 12.83170)
        return TrailGraph(
            nodes = listOf(
                TrailGraphNode(1, south.latitude, south.longitude),
                TrailGraphNode(2, westMid.latitude, westMid.longitude),
                TrailGraphNode(3, eastMid.latitude, eastMid.longitude),
                TrailGraphNode(4, north.latitude, north.longitude)
            ),
            edges = listOf(
                TrailGraphEdge(
                    id = TrailGraphEdgeId(1, 0),
                    fromNodeId = 1,
                    toNodeId = 2,
                    lengthMeters = RouteGeometry.distanceMeters(south, westMid),
                    name = "West Branch"
                ),
                TrailGraphEdge(
                    id = TrailGraphEdgeId(1, 1),
                    fromNodeId = 2,
                    toNodeId = 4,
                    lengthMeters = RouteGeometry.distanceMeters(westMid, north),
                    name = "West Branch"
                ),
                TrailGraphEdge(
                    id = TrailGraphEdgeId(2, 0),
                    fromNodeId = 1,
                    toNodeId = 3,
                    lengthMeters = RouteGeometry.distanceMeters(south, eastMid),
                    name = "East Branch"
                ),
                TrailGraphEdge(
                    id = TrailGraphEdgeId(2, 1),
                    fromNodeId = 3,
                    toNodeId = 4,
                    lengthMeters = RouteGeometry.distanceMeters(eastMid, north),
                    name = "East Branch"
                )
            )
        )
    }
}
