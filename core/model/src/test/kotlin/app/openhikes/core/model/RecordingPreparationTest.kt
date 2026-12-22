package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RecordingPreparationTest {
    private val baseMillis = 1_767_225_600_000L

    @Test
    fun droppedDuplicateHandsItsPauseBreakToTheFixKeptInItsPlace() {
        fun fix(seconds: Long, accuracy: Double = 5.0, flags: Int = RecordingPointFlags.NONE) = RecordingPoint(
            latitude = 47.71800 + seconds * 0.00001,
            longitude = 12.83100,
            timestampEpochMillis = baseMillis + seconds * 1_000L,
            horizontalAccuracyMeters = accuracy,
            flags = flags
        )
        val widgetResumed = RecordingPointFlags.WIDGET_SOURCED or RecordingPointFlags.RESUMED
        val points = listOf(
            fix(0),
            fix(10),
            fix(600, accuracy = 6.0, flags = RecordingPointFlags.RESUMED),
            fix(600, accuracy = 2.0),
            fix(610),
            fix(900),
            fix(903, flags = widgetResumed),
            fix(910),
            fix(1_197, flags = widgetResumed),
            fix(1_200),
            fix(1_210)
        )

        val normalized = RecordingPreparation.normalizedPoints(points)

        assertThat(normalized.map { (it.timestampEpochMillis - baseMillis) / 1_000L })
            .containsExactly(0L, 10L, 600L, 610L, 900L, 910L, 1_200L, 1_210L)
            .inOrder()
        assertThat(normalized[2].horizontalAccuracyMeters).isEqualTo(2.0)
        assertThat(normalized.map { it.hasFlag(RecordingPointFlags.RESUMED) })
            .containsExactly(false, false, true, false, true, false, true, false)
            .inOrder()
    }

    @Test
    fun normalizesOrderDeduplicatesWidgetFixesAndPreparesFinalStats() {
        val points = listOf(
            RecordingPoint(47.71900, 12.83100, baseMillis + 20_000L, 6.0, elevationMeters = 512.0),
            // Duplicate widget fix within 5 s of foreground fix -> dropped
            RecordingPoint(
                latitude = 47.71810,
                longitude = 12.83100,
                timestampEpochMillis = baseMillis + 2_000L,
                horizontalAccuracyMeters = 4.0,
                flags = RecordingPointFlags.WIDGET_SOURCED
            ),
            // Distinct widget fix outside 5 s window -> kept
            RecordingPoint(
                latitude = 47.71850,
                longitude = 12.83100,
                timestampEpochMillis = baseMillis + 10_000L,
                horizontalAccuracyMeters = 8.0,
                elevationMeters = 506.0,
                flags = RecordingPointFlags.WIDGET_SOURCED
            ),
            RecordingPoint(47.71800, 12.83100, baseMillis, 5.0, elevationMeters = 500.0)
        )

        val normalized = RecordingPreparation.normalizedPoints(points)
        assertThat(normalized.map { it.timestampEpochMillis })
            .containsExactly(baseMillis, baseMillis + 10_000L, baseMillis + 20_000L)
            .inOrder()

        val result = RecordingPreparation.prepare(points, baseMillis)
        assertThat(result).isInstanceOf(RecordingPreparationResult.Success::class.java)
        val prepared = (result as RecordingPreparationResult.Success).prepared
        assertThat(prepared.route).hasSize(3)
        assertThat(prepared.distanceMeters).isGreaterThan(100.0)
        assertThat(prepared.recordedSeconds).isWithin(0.01).of(20.0)
        assertThat(prepared.elevationGainMeters).isWithin(0.01).of(12.0)

        assertThat(RecordingPreparation.prepare(listOf(points.last()), baseMillis))
            .isEqualTo(RecordingPreparationResult.TooShort)
    }

    @Test
    fun phoneAndWatchSavesClearPlaceholderZerosAcrossPauses() {
        val points = listOf(
            heightFix(0L, 0.0),
            heightFix(10L, null),
            heightFix(600L, -0.0, flags = RecordingPointFlags.RESUMED),
            heightFix(610L, 0.0)
        )
        val expected = points.map { it.toRouteCoordinate().copy(elevationMeters = null) }
        val phone = RecordingPreparation.prepareForSave(points, baseMillis) as RecordingPreparationResult.Success
        val watch = RecordingPreparation.prepare(points, baseMillis) as RecordingPreparationResult.Success

        assertThat(phone.prepared.route).isEqualTo(expected)
        assertThat(watch.prepared.route).isEqualTo(expected)
        assertThat(phone.prepared.route[2].boundary).isEqualTo(RouteBoundary.PAUSED)
        assertThat(phone.prepared.elevationGainMeters).isNull()
        assertThat(watch.prepared.elevationLossMeters).isNull()
        assertThat(RecordingPreparation.normalizedPoints(points)).isEqualTo(points)
    }

    @Test
    fun measuredHeightsAcrossRunsAndSeaLevelCarriedFromTheTrailAreKept() {
        val mixed = listOf(
            heightFix(0L, 0.0),
            heightFix(10L, null),
            heightFix(600L, -1.5, flags = RecordingPointFlags.RESUMED),
            heightFix(610L, 0.0)
        )
        val mixedSave = RecordingPreparation.prepareForSave(mixed, baseMillis) as RecordingPreparationResult.Success
        assertThat(mixedSave.prepared.route).isEqualTo(mixed.map { it.toRouteCoordinate() })

        val carried = mixed.toMutableList()
        carried[0] = carried[0].copy(flags = RecordingPointFlags.CARRIED)
        carried[2] = carried[2].copy(elevationMeters = 0.0)
        val carriedSave = RecordingPreparation.prepareForSave(carried, baseMillis) as RecordingPreparationResult.Success
        assertThat(carriedSave.prepared.route.map { it.elevationMeters })
            .containsExactly(0.0, null, null, null)
            .inOrder()
    }

    @Test
    fun heightsCarriedFromATrailDoNotMakeZeroFixesLookMeasured() {
        val points = listOf(
            heightFix(0L, 500.0, flags = RecordingPointFlags.CARRIED),
            heightFix(10L, 510.0, flags = RecordingPointFlags.CARRIED),
            heightFix(20L, 0.0),
            heightFix(30L, -0.0)
        )

        val saved = RecordingPreparation.prepareForSave(points, baseMillis) as RecordingPreparationResult.Success

        assertThat(saved.prepared.route.map { it.elevationMeters }).containsExactly(500.0, 510.0, null, null).inOrder()
        assertThat(saved.prepared.elevationLossMeters).isEqualTo(0.0)
    }

    @Test
    fun aSignalGapAwayFromTrailsKeepsItsCheckAndNoRawTrace() {
        val prepared = saveBesideTrail(
            GeoCoordinate(47.70000, 12.80000),
            GeoCoordinate(47.70020, 12.80000),
            GeoCoordinate(47.70600, 12.80000),
            GeoCoordinate(47.70620, 12.80000)
        )

        val assembly = prepared.assembly!!
        val check = assembly.checks.single()
        assertThat(check.kind).isEqualTo(RouteCheck.Kind.GAP)
        assertThat(check.isBridged).isFalse()
        assertThat(check.savedChoice).isEqualTo(RouteCheck.Choice.Gps)
        assertThat(prepared.route).hasSize(4)
        assertThat(prepared.rawRoute).isEmpty()
        assertThat(assembly.isDrawable(raw = emptyList())).isTrue()
        // Whole without a trace, by the stored count or, where none was stored, by the check alone.
        assertThat(assembly.isWholeWith(savedSize = 4, rawSize = 0, keptRawSize = 0)).isTrue()
        assertThat(assembly.isWholeWith(savedSize = 4, rawSize = 0, keptRawSize = null)).isTrue()
        assertThat(assembly.isWholeWith(savedSize = 4, rawSize = 0, keptRawSize = 4)).isFalse()
        assertThat(assembly.isWholeWith(savedSize = 2, rawSize = 0, keptRawSize = 0)).isFalse()
    }

    @Test
    fun aGapBridgedByATrailTheFixesWereOnNeedsTheCountToSayNoTraceWasKept() {
        val prepared = saveBesideTrail(GeoCoordinate(47.71800, 12.83100), GeoCoordinate(47.72180, 12.83100))

        val assembly = prepared.assembly!!
        assertThat(assembly.checks.single().savedChoice).isEqualTo(RouteCheck.Choice.Matched)
        assertThat(prepared.rawRoute).isEmpty()
        assertThat(assembly.isWholeWith(savedSize = 2, rawSize = 0, keptRawSize = 0)).isTrue()
        assertThat(assembly.isWholeWith(savedSize = 2, rawSize = 0, keptRawSize = null)).isFalse()
    }

    @Test
    fun aLineMovedOntoATrailIsNotWholeWithoutTheTraceItKept() {
        val prepared = saveBesideTrail(
            GeoCoordinate(47.71800, 12.83105),
            GeoCoordinate(47.71820, 12.83105),
            GeoCoordinate(47.72200, 12.83105)
        )

        val assembly = prepared.assembly!!
        val saved = prepared.route.size
        assertThat(prepared.rawRoute).hasSize(3)
        assertThat(assembly.isWholeWith(savedSize = saved, rawSize = 3, keptRawSize = 3)).isTrue()
        assertThat(assembly.isWholeWith(savedSize = saved, rawSize = 3, keptRawSize = null)).isTrue()
        assertThat(assembly.isWholeWith(savedSize = saved, rawSize = 0, keptRawSize = 3)).isFalse()
        assertThat(assembly.isWholeWith(savedSize = saved, rawSize = 0, keptRawSize = null)).isFalse()
        assertThat(assembly.isWholeWith(savedSize = saved, rawSize = 2, keptRawSize = 3)).isFalse()
        assertThat(assembly.isWholeWith(savedSize = saved, rawSize = 2, keptRawSize = null)).isFalse()
    }

    @Test
    fun requiresAtLeastOneUnpausedDrawableLegToPrepareOrOfferSave() {
        val first = RecordingPoint(47.71800, 12.83100, baseMillis, 5.0)
        val resumedElsewhere = RecordingPoint(
            latitude = 47.71950,
            longitude = 12.83100,
            timestampEpochMillis = baseMillis + 60_000L,
            horizontalAccuracyMeters = 5.0,
            flags = RecordingPointFlags.RESUMED
        )
        val separatedPair = listOf(first, resumedElsewhere)

        assertThat(RecordingPreparation.hasDrawableLeg(separatedPair)).isFalse()
        assertThat(RecordingPreparation.hasDrawableRouteLeg(separatedPair.map { it.toRouteCoordinate() })).isFalse()
        assertThat(
            RecordingPreparation.prepare(separatedPair, baseMillis)
        ).isEqualTo(RecordingPreparationResult.TooShort)
        assertThat(
            RecordingStopStep.resolve(
                hasDrawableLeg = RecordingPreparation.hasDrawableLeg(separatedPair),
                holdsKeepsakes = false
            )
        ).isEqualTo(RecordingStopStep.END_EMPTY)

        val continuedLeg = separatedPair + RecordingPoint(47.72010, 12.83100, baseMillis + 70_000L, 5.0)
        assertThat(RecordingPreparation.hasDrawableLeg(continuedLeg)).isTrue()
        assertThat(RecordingPreparation.hasDrawableRouteLeg(continuedLeg.map { it.toRouteCoordinate() })).isTrue()
        assertThat(RecordingPreparation.prepare(continuedLeg, baseMillis))
            .isInstanceOf(RecordingPreparationResult.Success::class.java)
    }

    private fun heightFix(seconds: Long, elevation: Double?, flags: Int = RecordingPointFlags.NONE) = RecordingPoint(
        latitude = 47.71800 + seconds * 0.00001,
        longitude = 12.83100,
        timestampEpochMillis = baseMillis + seconds * 1_000L,
        horizontalAccuracyMeters = 5.0,
        elevationMeters = elevation,
        flags = flags
    )

    /** A recording saved with one straight north-south trail at 12.83100° E in the downloaded data. */
    private fun saveBesideTrail(vararg fixes: GeoCoordinate): PreparedRecording {
        val graph = TrailGraph(
            nodes = listOf(TrailGraphNode(1, 47.71700, 12.83100), TrailGraphNode(2, 47.72400, 12.83100)),
            edges = listOf(
                TrailGraphEdge(
                    id = TrailGraphEdgeId(10, 0),
                    fromNodeId = 1,
                    toNodeId = 2,
                    lengthMeters = 778.4,
                    name = "Ridge Path"
                )
            )
        )
        val points = fixes.mapIndexed { index, fix ->
            RecordingPoint(fix.latitude, fix.longitude, baseMillis + index * 200_000L, 5.0)
        }
        val result = RecordingPreparation.prepareForSave(points, baseMillis, graph)
        return (result as RecordingPreparationResult.Success).prepared
    }
}
