package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RouteReviewSectionAndAssemblyTest {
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
    fun prepareForSaveBuildsReversibleAssemblyWithLosslessRoundTripAndGpsToggle() {
        val baseMillis = 1_780_000_000_000L
        val recordedPoints = reviewableTrace.mapIndexed { idx, coord ->
            RecordingPoint(
                latitude = coord.latitude,
                longitude = coord.longitude,
                timestampEpochMillis = baseMillis + idx * 10_000L,
                horizontalAccuracyMeters = 5.0,
                elevationMeters = 540.0 + idx * 2.0
            )
        }

        val prep = RecordingPreparation.prepareForSave(
            points = recordedPoints,
            startedAtEpochMillis = baseMillis,
            graph = ridgeGraph
        ) as RecordingPreparationResult.Success
        val prepared = prep.prepared

        assertThat(prepared.matchedTrailName).isEqualTo("Thumsee Ridge Path")
        assertThat(prepared.rawRoute).hasSize(3)
        val assembly = prepared.assembly
        assertThat(assembly).isNotNull()
        assertThat(assembly!!.checks).hasSize(1)
        val check = assembly.checks.single()
        assertThat(check.kind).isEqualTo(RouteCheck.Kind.SNAPPED)
        assertThat(check.choice).isEqualTo(RouteCheck.Choice.Matched)
        assertThat(check.savedChoice).isEqualTo(RouteCheck.Choice.Matched)
        assertThat(check.isChecked).isFalse()
        assertThat(assembly.uncheckedCount).isEqualTo(1)
        assertThat(assembly.isAsSaved).isTrue()
        assertThat(assembly.isDrawable(prepared.rawRoute)).isTrue()

        val rebuiltDefault = assembly.line(saved = prepared.route, raw = prepared.rawRoute)
        assertThat(rebuiltDefault.route).isEqualTo(prepared.route)

        val gpsAssembly = assembly.copy(checks = listOf(check.copy(choice = RouteCheck.Choice.Gps)))
        assertThat(gpsAssembly.isAsSaved).isFalse()
        val rebuiltGps = gpsAssembly.line(saved = prepared.route, raw = prepared.rawRoute)
        assertThat(rebuiltGps.route.map { it.coordinate }).isEqualTo(reviewableTrace)

        val lookedThenReset = gpsAssembly.looked.asSaved
        assertThat(lookedThenReset.uncheckedCount).isEqualTo(0)
        assertThat(lookedThenReset.isAsSaved).isTrue()
        assertThat(lookedThenReset.checks.single().choice).isEqualTo(RouteCheck.Choice.Matched)
        assertThat(lookedThenReset.checks.single().isChecked).isTrue()

        assertThat(gpsAssembly.isDrawable(emptyList())).isFalse()
    }

    @Test
    fun routeTrimLineMeasuresChecksAndMapsHandleAnchorsAcrossChoiceSwitch() {
        val baseMillis = 1_780_000_000_000L
        val recordedPoints = reviewableTrace.mapIndexed { idx, coord ->
            RecordingPoint(
                latitude = coord.latitude,
                longitude = coord.longitude,
                timestampEpochMillis = baseMillis + idx * 10_000L,
                horizontalAccuracyMeters = 5.0,
                elevationMeters = 540.0 + idx * 2.0
            )
        }
        val prepared = (
            RecordingPreparation.prepareForSave(
                points = recordedPoints,
                startedAtEpochMillis = baseMillis,
                graph = ridgeGraph
            ) as RecordingPreparationResult.Success
            ).prepared
        val assembly = prepared.assembly!!
        val checkId = assembly.checks.single().id
        val edit = RouteEdit(assembly = assembly)
        val sources = RouteEditSources(
            current = prepared.route,
            saved = prepared.route,
            raw = prepared.rawRoute,
            edit = edit
        )

        val matchedLine = RouteTrimLine.measure(sources, assembly = assembly)
        assertThat(matchedLine.coordinatesOfCheck(checkId)).isNotEmpty()
        assertThat(matchedLine.metersOfCheck(checkId)).isNotNull()

        val gpsAssembly = assembly.copy(
            checks = assembly.checks.map { it.copy(choice = RouteCheck.Choice.Gps) }
        )
        val gpsLine = RouteTrimLine.measure(sources, assembly = gpsAssembly)

        // A handle inside a changed check widens to the edge of that check so nothing new is clipped.
        val mappedStart = matchedLine.metersMatching(
            distanceMeters = matchedLine.totalMeters * 0.5,
            other = gpsLine,
            handle = RouteTrimHandle.START
        )
        val mappedEnd = matchedLine.metersMatching(
            distanceMeters = matchedLine.totalMeters * 0.5,
            other = gpsLine,
            handle = RouteTrimHandle.END
        )
        assertThat(mappedStart).isEqualTo(0.0)
        assertThat(mappedEnd).isWithin(1e-6).of(gpsLine.totalMeters)
    }

    @Test
    fun routeReviewSectionDefaultsAndUncheckedEditState() {
        val snappedCheck = RouteCheck(
            id = 0,
            kind = RouteCheck.Kind.SNAPPED,
            savedChoice = RouteCheck.Choice.Matched,
            savedRange = RouteIndexRange(0, 2),
            rawRange = RouteIndexRange(0, 2),
            trailName = "Thumsee Ridge Path"
        )
        val edit = RouteEdit(
            assembly = RouteAssembly(
                pieces = listOf(RouteAssembly.Piece.Check(0)),
                checks = listOf(snappedCheck)
            ),
            notOnFoot = RouteEdit.NotOnFoot(trailingMeters = 1_200.0, isChecked = false)
        )

        assertThat(edit.isOwedALook).isTrue()
        assertThat(edit.uncheckedCount).isEqualTo(1)
        assertThat(edit.uncheckedNotOnFoot?.totalMeters).isEqualTo(1_200.0)

        val looked = edit.looked
        assertThat(looked.isOwedALook).isFalse()
        assertThat(looked.uncheckedCount).isEqualTo(0)
        assertThat(looked.uncheckedNotOnFoot).isNull()
    }

    @Test
    fun recordingPauseSplitsReviewSectionsAndKeepsPauseJumpOutsideChecks() {
        val baseMillis = 1_780_000_000_000L
        val recordedPoints = listOf(
            RecordingPoint(47.71840, 12.83180, baseMillis, 5.0, 540.0),
            RecordingPoint(47.71850, 12.83180, baseMillis + 10_000L, 5.0, 542.0),
            RecordingPoint(
                latitude = 47.71875,
                longitude = 12.83180,
                timestampEpochMillis = baseMillis + 120_000L,
                horizontalAccuracyMeters = 5.0,
                elevationMeters = 546.0,
                flags = RecordingPointFlags.RESUMED
            ),
            RecordingPoint(47.71885, 12.83180, baseMillis + 130_000L, 5.0, 548.0)
        )

        val prepared = (
            RecordingPreparation.prepareForSave(
                points = recordedPoints,
                startedAtEpochMillis = baseMillis,
                graph = ridgeGraph
            ) as RecordingPreparationResult.Success
            ).prepared
        val match = requireNotNull(prepared.matchResult)
        val sections = RouteReviewSection.sections(match)

        assertThat(sections).hasSize(2)
        assertThat(sections[0].legIndices).containsExactly(0)
        assertThat(sections[1].legIndices).containsExactly(2)

        val assembly = requireNotNull(prepared.assembly)
        assertThat(assembly.checks).hasSize(2)
        assertThat(assembly.pieces).containsExactly(
            RouteAssembly.Piece.Check(0),
            RouteAssembly.Piece.Kept(RouteIndexRange(1, 2)),
            RouteAssembly.Piece.Check(1)
        ).inOrder()

        val sources = RouteEditSources(
            current = prepared.route,
            saved = prepared.route,
            raw = prepared.rawRoute,
            edit = RouteEdit(assembly = assembly)
        )
        val trimLine = RouteTrimLine.measure(sources, assembly = assembly)
        assertThat(trimLine.coordinatesOfCheck(0)).hasSize(2)
        assertThat(trimLine.coordinatesOfCheck(1)).hasSize(2)

        val firstGps = assembly.copy(
            checks = assembly.checks.map { check ->
                if (check.id == 0) check.copy(choice = RouteCheck.Choice.Gps) else check
            }
        )
        val toggled = firstGps.line(saved = prepared.route, raw = prepared.rawRoute)
        assertThat(toggled.route).hasSize(4)
        assertThat(toggled.route[2].isPauseBoundary).isTrue()
        assertThat(toggled.route.map { it.timestampEpochMillis }).containsExactly(
            baseMillis,
            baseMillis + 10_000L,
            baseMillis + 120_000L,
            baseMillis + 130_000L
        ).inOrder()
    }
}
