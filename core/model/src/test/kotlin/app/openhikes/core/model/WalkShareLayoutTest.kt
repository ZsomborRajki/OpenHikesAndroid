package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WalkShareLayoutTest {
    private val canvas = WalkShareSize(width = 400.0, height = 800.0)
    private val box = WalkShareSize(width = 100.0, height = 60.0)
    private val step = 20.0

    @Test
    fun clampsBoxToCanvasEdges() {
        val topLeft = WalkShareLayout.clampedCenter(WalkSharePoint(-50.0, -50.0), box, canvas)
        val farRight = WalkShareLayout.clampedCenter(WalkSharePoint(900.0, 300.0), box, canvas)

        assertThat(topLeft).isEqualTo(WalkSharePoint(50.0, 30.0))
        assertThat(farRight).isEqualTo(WalkSharePoint(350.0, 300.0))
    }

    @Test
    fun keepsBoxClearOfWordmarkBand() {
        val bottom = WalkShareLayout.clampedCenter(WalkSharePoint(200.0, 800.0), box, canvas)
        val usableHeight = canvas.height * (1.0 - WalkShareLayout.WORDMARK_BAND)

        assertThat(bottom.y + box.height / 2.0).isAtMost(usableHeight + 1e-9)
    }

    @Test
    fun centersOversizedBoxOnAvailableRoom() {
        val wide = WalkShareSize(width = 500.0, height = 60.0)
        val center = WalkShareLayout.clampedCenter(WalkSharePoint(10.0, 300.0), wide, canvas)

        assertThat(center.x).isEqualTo(canvas.width / 2.0)
    }

    @Test
    fun snapsWithinSnapDistanceOnly() {
        val near = WalkShareLayout.snapped(WalkSharePoint(205.0, 120.0), canvas)
        val far = WalkShareLayout.snapped(WalkSharePoint(240.0, 120.0), canvas)

        assertThat(near.isSnapped).isTrue()
        assertThat(near.center).isEqualTo(WalkSharePoint(200.0, 120.0))
        assertThat(far.isSnapped).isFalse()
        assertThat(far.center).isEqualTo(WalkSharePoint(240.0, 120.0))
    }

    @Test
    fun dragsFromClampedDrawnCenterWhenBoxOutgrewStoredCenter() {
        val stored = WalkSharePoint(x = 25.0 / canvas.width, y = 0.5)

        val atRest = WalkShareLayout.target(stored, WalkShareSize.Zero, box, canvas)
        val dragged = WalkShareLayout.target(stored, WalkShareSize(width = 30.0, height = 0.0), box, canvas)

        assertThat(atRest.center).isEqualTo(WalkSharePoint(50.0, 400.0))
        assertThat(atRest.isSnapped).isFalse()
        assertThat(dragged.center).isEqualTo(WalkSharePoint(80.0, 400.0))
    }

    @Test
    fun snapsOnlyWhileDraggedAndNeverAtRest() {
        val stored = WalkSharePoint(x = 205.0 / canvas.width, y = 0.5)

        val atRest = WalkShareLayout.target(stored, WalkShareSize.Zero, box, canvas)
        val nudged = WalkShareLayout.target(stored, WalkShareSize(width = 1.0, height = 0.0), box, canvas)

        assertThat(atRest.center.x).isWithin(1e-9).of(205.0)
        assertThat(atRest.isSnapped).isFalse()
        assertThat(nudged.center.x).isWithin(1e-9).of(200.0)
        assertThat(nudged.isSnapped).isTrue()
    }

    @Test
    fun togglingEnforcesOneToFourLimitAndMenuOrder() {
        val full = WalkShareLayout.Standard
        assertThat(full.shownStats).hasSize(WalkShareStat.MAXIMUM_SHOWN)
        assertThat(full.toggling(WalkShareStat.DATE)).isEqualTo(full)

        val single = full.copy(shownStats = listOf(WalkShareStat.TIME))
        assertThat(single.toggling(WalkShareStat.TIME)).isEqualTo(single)

        val two = full.copy(shownStats = listOf(WalkShareStat.TIME, WalkShareStat.DISTANCE))
        assertThat(two.toggling(WalkShareStat.ASCENT).shownStats)
            .containsExactly(WalkShareStat.DISTANCE, WalkShareStat.ASCENT, WalkShareStat.TIME)
            .inOrder()
        assertThat(two.toggling(WalkShareStat.DISTANCE).shownStats)
            .containsExactly(WalkShareStat.TIME)
    }

    @Test
    fun jsonRoundTripCorruptFallbackAndSanitization() {
        val custom = WalkShareLayout.Standard.copy(
            stats = WalkShareWidgetPlacement(WalkSharePoint(0.25, 0.75), scale = 1.4),
            routeStyle = WalkShareBoxStyle.CARD,
            lineColor = WalkShareLineColor.TRAIL
        )
        assertThat(WalkShareLayout.decodeJsonOrStandard(custom.encodeJson())).isEqualTo(custom)
        assertThat(WalkShareLayout.decodeJsonOrStandard(null)).isEqualTo(WalkShareLayout.Standard)
        assertThat(WalkShareLayout.decodeJsonOrStandard("not json")).isEqualTo(WalkShareLayout.Standard)

        val invalid = WalkShareLayout.Standard.copy(
            route = WalkShareWidgetPlacement(WalkSharePoint(0.5, 0.5), scale = 40.0),
            shownStats = emptyList()
        )
        val restored = WalkShareLayout.decodeJsonOrStandard(invalid.encodeJson())
        assertThat(restored.route.scale).isEqualTo(WalkShareWidgetPlacement.MAX_SCALE)
        assertThat(restored.shownStats).isEqualTo(WalkShareStat.defaultShown)
    }

    @Test
    fun stepsMoveByStepFractionStopAtEdgesAndDoNotSnap() {
        val center = WalkSharePoint(0.5, 0.5)
        for (direction in WalkShareStep.entries) {
            val moved = WalkShareLayout.stepped(center, direction, box, canvas)
            assertThat(moved.x).isWithin(1e-9).of(200.0 + direction.direction.dx * step)
            assertThat(moved.y).isWithin(1e-9).of(400.0 + direction.direction.dy * step)
        }

        val flushLeft = WalkSharePoint(50.0 / canvas.width, 0.5)
        assertThat(WalkShareLayout.stepped(flushLeft, WalkShareStep.LEFT, box, canvas))
            .isEqualTo(WalkSharePoint(50.0, 400.0))

        val usableHeight = canvas.height * (1.0 - WalkShareLayout.WORDMARK_BAND)
        val flushWordmark = WalkSharePoint(0.5, (usableHeight - box.height / 2.0) / canvas.height)
        val movedDown = WalkShareLayout.stepped(flushWordmark, WalkShareStep.DOWN, box, canvas)
        assertThat(movedDown.y + box.height / 2.0).isAtMost(usableHeight + 1e-9)

        val outgrownLeft = WalkSharePoint(25.0 / canvas.width, 0.5)
        assertThat(WalkShareLayout.stepped(outgrownLeft, WalkShareStep.RIGHT, box, canvas).x)
            .isWithin(1e-9).of(50.0 + step)

        val nearMiddle = WalkSharePoint(195.0 / canvas.width, 0.5)
        assertThat(WalkShareLayout.stepped(nearMiddle, WalkShareStep.RIGHT, box, canvas).x)
            .isWithin(1e-9).of(215.0)
    }

    @Test
    fun centeredAndRegionGridCoverUsableNinths() {
        val centered = WalkShareLayout.centered(WalkSharePoint(0.1, 0.3), box, canvas)
        assertThat(centered).isEqualTo(WalkSharePoint(200.0, 240.0))

        val usableHeight = canvas.height * (1.0 - WalkShareLayout.WORDMARK_BAND)
        assertThat(WalkShareLayout.region(WalkSharePoint(10.0, 10.0), canvas)).isEqualTo(WalkShareRegion.TOP_LEFT)
        assertThat(WalkShareLayout.region(WalkSharePoint(200.0, usableHeight / 2.0), canvas))
            .isEqualTo(WalkShareRegion.CENTER)
        assertThat(WalkShareLayout.region(WalkSharePoint(390.0, usableHeight - 1.0), canvas))
            .isEqualTo(WalkShareRegion.BOTTOM_RIGHT)
        assertThat(WalkShareLayout.region(WalkSharePoint(200.0, 10.0), canvas)).isEqualTo(WalkShareRegion.TOP)
        assertThat(WalkShareLayout.region(WalkSharePoint(500.0, 900.0), canvas))
            .isEqualTo(WalkShareRegion.BOTTOM_RIGHT)
    }

    @Test
    fun fitFactorScalesDownBoxesExceedingWidthOrUsableHeight() {
        assertThat(WalkShareLayout.fitFactor(WalkShareSize(width = 200.0, height = 100.0), canvas))
            .isEqualTo(1.0)
        assertThat(WalkShareLayout.fitFactor(WalkShareSize(width = 500.0, height = 100.0), canvas))
            .isWithin(1e-9).of(0.8)

        val landscape = WalkShareSize(width = 800.0, height = 400.0)
        val usableHeight = landscape.height * (1.0 - WalkShareLayout.WORDMARK_BAND)
        assertThat(WalkShareLayout.fitFactor(WalkShareSize(width = 400.0, height = 400.0), landscape))
            .isWithin(1e-9).of(usableHeight / 400.0)
    }
}
