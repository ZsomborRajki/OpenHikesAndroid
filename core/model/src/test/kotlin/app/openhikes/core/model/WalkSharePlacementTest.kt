package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WalkSharePlacementTest {
    private val canvas = WalkShareSize(width = 400.0, height = 800.0)
    private val box = WalkShareSize(width = 100.0, height = 60.0)
    private val margin = 18.0
    private val usableBottom = canvas.height * (1.0 - WalkShareLayout.WORDMARK_BAND)
    private val step = 20.0

    private fun dragged(
        from: WalkSharePoint,
        by: WalkShareSize,
        others: List<WalkShareRect> = emptyList()
    ): WalkShareTarget = WalkShareLayout.target(
        center = WalkSharePoint(from.x / canvas.width, from.y / canvas.height),
        translation = by,
        boxSize = box,
        canvas = canvas,
        others = others
    )

    @Test
    fun aBoxDraggedPastAnEdgeStopsAtTheMarginAndNeverCoversTheWordmark() {
        val topLeft = WalkShareLayout.clampedCenter(WalkSharePoint(-50.0, -50.0), box, canvas)
        val farRight = WalkShareLayout.clampedCenter(WalkSharePoint(900.0, 300.0), box, canvas)
        val bottom = WalkShareLayout.clampedCenter(WalkSharePoint(200.0, 800.0), box, canvas)

        assertThat(topLeft).isEqualTo(WalkSharePoint(margin + 50.0, margin + 30.0))
        assertThat(farRight).isEqualTo(WalkSharePoint(canvas.width - margin - 50.0, 300.0))
        assertThat(bottom.y + box.height / 2.0).isWithin(1e-9).of(usableBottom)
    }

    @Test
    fun aBoxWiderThanTheCardIsCenteredOnIt() {
        val wide = WalkShareSize(width = 500.0, height = 60.0)
        val center = WalkShareLayout.clampedCenter(WalkSharePoint(10.0, 300.0), wide, canvas)

        assertThat(center.x).isEqualTo(canvas.width / 2.0)
    }

    @Test
    fun closeToTheCardsMiddlesSnapsToThemAndFurtherDoesNot() {
        val nearUpright = dragged(WalkSharePoint(240.0, 120.0), WalkShareSize(-35.0, 0.0))
        val farUpright = dragged(WalkSharePoint(240.0, 120.0), WalkShareSize(-10.0, 0.0))
        val nearLevel = dragged(WalkSharePoint(120.0, 300.0), WalkShareSize(0.0, 95.0))

        assertThat(nearUpright.center).isEqualTo(WalkSharePoint(200.0, 120.0))
        assertThat(nearUpright.guides).isEqualTo(WalkShareGuides(vertical = 200.0))
        assertThat(nearUpright.stored.x).isEqualTo(0.5)
        assertThat(farUpright.center).isEqualTo(WalkSharePoint(230.0, 120.0))
        assertThat(farUpright.guides.isEmpty).isTrue()
        assertThat(nearLevel.center).isEqualTo(WalkSharePoint(120.0, 400.0))
        assertThat(nearLevel.guides).isEqualTo(WalkShareGuides(horizontal = 400.0))
    }

    @Test
    fun aBoxThatReachesAMarginIsHeldAgainstItAndStoredSo() {
        val past = dragged(WalkSharePoint(200.0, 300.0), WalkShareSize(-400.0, 0.0))
        val near = dragged(WalkSharePoint(200.0, 300.0), WalkShareSize(-127.0, 0.0))
        val bottom = dragged(WalkSharePoint(150.0, 300.0), WalkShareSize(0.0, 900.0))

        for (target in listOf(past, near)) {
            assertThat(target.center.x).isEqualTo(margin + box.width / 2.0)
            assertThat(target.guides.vertical).isEqualTo(margin)
            assertThat(target.stored.x).isEqualTo(0.0)
        }
        assertThat(bottom.center.y + box.height / 2.0).isWithin(1e-9).of(usableBottom)
        assertThat(bottom.stored.y).isEqualTo(1.0)
        assertThat(bottom.stored.x).isEqualTo(150.0 / canvas.width)
    }

    @Test
    fun aBoxStoredAgainstAMarginIsDrawnThereAtWhateverSizeItIs() {
        val held = WalkSharePoint(1.0, 0.0)

        for (size in listOf(box, WalkShareSize(220.0, 180.0))) {
            val drawn = WalkShareLayout.drawnCenter(held, size, canvas)
            assertThat(drawn.x + size.width / 2.0).isWithin(1e-9).of(canvas.width - margin)
            assertThat(drawn.y - size.height / 2.0).isWithin(1e-9).of(margin)
        }
    }

    @Test
    fun aDraggedBoxLinesUpWithAnotherBoxsEdgesAndMiddle() {
        val other = WalkShareRect(x = 250.0, y = 500.0, width = 60.0, height = 40.0)

        val left = dragged(WalkSharePoint(240.0, 200.0), WalkShareSize(63.0, 0.0), listOf(other))
        val middle = dragged(WalkSharePoint(240.0, 200.0), WalkShareSize(39.0, 0.0), listOf(other))
        val right = dragged(WalkSharePoint(240.0, 200.0), WalkShareSize(22.0, 0.0), listOf(other))
        val top = dragged(WalkSharePoint(100.0, 480.0), WalkShareSize(0.0, 47.0), listOf(other))
        val nothingNear = dragged(WalkSharePoint(100.0, 200.0), WalkShareSize(30.0, 20.0), listOf(other))

        assertThat(left.center.x).isEqualTo(300.0)
        assertThat(left.guides.vertical).isEqualTo(250.0)
        assertThat(left.stored.x).isEqualTo(300.0 / canvas.width)
        assertThat(middle.center.x).isEqualTo(280.0)
        assertThat(middle.guides.vertical).isEqualTo(280.0)
        assertThat(right.center.x).isEqualTo(260.0)
        assertThat(right.guides.vertical).isEqualTo(310.0)
        assertThat(top.center.y).isEqualTo(530.0)
        assertThat(top.guides.horizontal).isEqualTo(500.0)
        assertThat(nothingNear.center).isEqualTo(WalkSharePoint(130.0, 220.0))
        assertThat(nothingNear.guides).isEqualTo(WalkShareGuides.Empty)
    }

    @Test
    fun aBoxThatOutgrewItsStoredCenterDragsFromWhereItIsDrawnAndSnapsOnlyWhileDragged() {
        val outgrown = WalkSharePoint(x = 25.0 / canvas.width, y = 0.3)
        val nearMiddle = WalkSharePoint(x = 205.0 / canvas.width, y = 0.3)

        val atRest = WalkShareLayout.target(outgrown, WalkShareSize.Zero, box, canvas)
        val pulled = WalkShareLayout.target(outgrown, WalkShareSize(30.0, 0.0), box, canvas)
        val restingNearMiddle = WalkShareLayout.target(nearMiddle, WalkShareSize.Zero, box, canvas)
        val nudged = WalkShareLayout.target(nearMiddle, WalkShareSize(1.0, 0.0), box, canvas)

        assertThat(atRest.center).isEqualTo(WalkSharePoint(margin + 50.0, 240.0))
        assertThat(atRest.guides.isEmpty).isTrue()
        assertThat(atRest.stored).isEqualTo(outgrown)
        assertThat(pulled.center).isEqualTo(WalkSharePoint(margin + 80.0, 240.0))
        assertThat(restingNearMiddle.center.x).isWithin(1e-9).of(205.0)
        assertThat(restingNearMiddle.guides.isEmpty).isTrue()
        assertThat(nudged.center.x).isEqualTo(200.0)
        assertThat(nudged.guides.isEmpty).isFalse()
    }

    @Test
    fun aBoxWithNoRoomToMoveLinesUpWithNothing() {
        val target = WalkShareLayout.target(
            center = WalkSharePoint(0.5, 0.3),
            translation = WalkShareSize(40.0, 0.0),
            boxSize = WalkShareSize(500.0, 60.0),
            canvas = canvas
        )

        assertThat(target.center.x).isEqualTo(canvas.width / 2.0)
        assertThat(target.guides.vertical).isNull()
    }

    @Test
    fun aResizedBoxKeepsTheMarginItIsHeldAgainstAndStoresWhereItWasPulledBack() {
        val held = WalkSharePoint(0.0, 0.5)
        val grown = WalkShareSize(300.0, 60.0)

        val settled = WalkShareLayout.settledCenter(held, grown, canvas)
        val loose = WalkShareLayout.settledCenter(WalkSharePoint(0.9, 0.5), grown, canvas)

        assertThat(settled).isEqualTo(held)
        assertThat(loose.x * canvas.width + grown.width / 2.0).isWithin(1e-9).of(canvas.width - margin)
        assertThat(loose.y).isEqualTo(0.5)
    }

    @Test
    fun aWideBoxHeldAgainstEitherSideIsDrawnInTheBottomMiddle() {
        val square = WalkShareSize(300.0, 300.0)
        val wide = WalkShareSize(240.0, 90.0)
        val centersByAnchor = mapOf(0.0 to 133.5, 1.0 to 166.5)

        for ((anchor, drawnX) in centersByAnchor) {
            val stored = WalkSharePoint(anchor, 1.0)
            val settled = WalkShareLayout.settledCenter(stored, wide, square)
            val drawn = WalkShareLayout.drawnCenter(settled, wide, square)

            assertThat(settled).isEqualTo(stored)
            assertThat(drawn).isEqualTo(WalkSharePoint(drawnX, 231.0))
            assertThat(WalkShareLayout.region(drawn, square)).isEqualTo(WalkShareRegion.BOTTOM)
        }
    }

    @Test
    fun aBoxWithNoRoomOnAnAxisKeepsWhatItStoredThere() {
        val room = canvas.width - margin * 2.0

        for (width in listOf(500.0, room, room - 0.5)) {
            val target = WalkShareLayout.target(
                center = WalkSharePoint(0.0, 0.3),
                translation = WalkShareSize(40.0, 100.0),
                boxSize = WalkShareSize(width, 60.0),
                canvas = canvas
            )

            assertThat(target.stored.x).isEqualTo(0.0)
            assertThat(target.stored.y).isWithin(1e-9).of(340.0 / canvas.height)
        }
    }

    @Test
    fun aBoxGrownAsWideAsTheCardKeepsWhereItStoodAcross() {
        val stored = WalkSharePoint(0.3, 0.02)
        val wide = WalkShareSize(canvas.width - margin * 2.0 - 0.5, 60.0)

        val settled = WalkShareLayout.settledCenter(stored, wide, canvas)

        assertThat(settled.x).isEqualTo(0.3)
        assertThat(settled.y * canvas.height).isWithin(1e-9).of(margin + wide.height / 2.0)
    }

    @Test
    fun steppingAcrossTheCardEndsHeldAgainstEachMarginAndStaysThere() {
        val corner = WalkSharePoint(0.0, 1.0)
        val toTheRight = (1..40).fold(corner) { at, _ ->
            WalkShareLayout.stepped(at, WalkShareStep.RIGHT, box, canvas)
        }
        val back = (1..40).fold(toTheRight) { at, _ ->
            WalkShareLayout.stepped(at, WalkShareStep.LEFT, box, canvas)
        }

        assertThat(toTheRight).isEqualTo(WalkSharePoint(1.0, 1.0))
        assertThat(back).isEqualTo(corner)
    }

    @Test
    fun stepsMoveByStepFractionAndDoNotSnap() {
        val center = WalkSharePoint(0.5, 0.5)
        for (direction in WalkShareStep.entries) {
            val moved = WalkShareLayout.stepped(center, direction, box, canvas)
            assertThat(moved.x * canvas.width).isWithin(1e-9).of(200.0 + direction.direction.dx * step)
            assertThat(moved.y * canvas.height).isWithin(1e-9).of(400.0 + direction.direction.dy * step)
        }

        val nearMiddle = WalkSharePoint(195.0 / canvas.width, 0.5)
        assertThat(WalkShareLayout.stepped(nearMiddle, WalkShareStep.RIGHT, box, canvas).x * canvas.width)
            .isWithin(1e-9).of(215.0)
    }

    @Test
    fun aStepKeepsTheMarginOnTheAxisItIsNotOn() {
        val corner = WalkSharePoint(0.0, 1.0)

        val raised = WalkShareLayout.stepped(corner, WalkShareStep.UP, box, canvas)
        val moved = WalkShareLayout.stepped(corner, WalkShareStep.RIGHT, box, canvas)

        assertThat(raised.x).isEqualTo(0.0)
        assertThat(raised.y * canvas.height).isWithin(1e-9).of(usableBottom - box.height / 2.0 - step)
        assertThat(moved.x * canvas.width).isWithin(1e-9).of(margin + box.width / 2.0 + step)
        assertThat(moved.y).isEqualTo(1.0)
    }

    @Test
    fun aStepThatComesToAMarginHoldsTheBoxAgainstIt() {
        val corner = WalkSharePoint(0.0, 1.0)
        val nearRight = WalkSharePoint((canvas.width - margin - box.width / 2.0 - step / 2.0) / canvas.width, 0.5)

        val awayAndBack = WalkShareLayout.stepped(
            WalkShareLayout.stepped(corner, WalkShareStep.RIGHT, box, canvas),
            WalkShareStep.LEFT,
            box,
            canvas
        )

        assertThat(awayAndBack).isEqualTo(corner)
        assertThat(WalkShareLayout.stepped(corner, WalkShareStep.DOWN, box, canvas)).isEqualTo(corner)
        assertThat(WalkShareLayout.stepped(nearRight, WalkShareStep.RIGHT, box, canvas))
            .isEqualTo(WalkSharePoint(1.0, 0.5))
    }

    @Test
    fun centeredKeepsTheHeightAndRegionGridCoversTheUsableNinths() {
        assertThat(WalkShareLayout.centered(WalkSharePoint(0.0, 1.0))).isEqualTo(WalkSharePoint(0.5, 1.0))

        assertThat(WalkShareLayout.region(WalkSharePoint(10.0, 10.0), canvas)).isEqualTo(WalkShareRegion.TOP_LEFT)
        assertThat(WalkShareLayout.region(WalkSharePoint(200.0, usableBottom / 2.0), canvas))
            .isEqualTo(WalkShareRegion.CENTER)
        assertThat(WalkShareLayout.region(WalkSharePoint(390.0, usableBottom - 1.0), canvas))
            .isEqualTo(WalkShareRegion.BOTTOM_RIGHT)
        assertThat(WalkShareLayout.region(WalkSharePoint(200.0, 10.0), canvas)).isEqualTo(WalkShareRegion.TOP)
    }

    @Test
    fun fitFactorScalesDownBoxesExceedingTheSafeFrame() {
        val safe = WalkShareLayout.safeFrame(canvas)

        assertThat(WalkShareLayout.fitFactor(WalkShareSize(200.0, 100.0), canvas)).isEqualTo(1.0)
        assertThat(WalkShareLayout.fitFactor(WalkShareSize(safe.width * 2.0, 100.0), canvas))
            .isWithin(1e-9).of(0.5)
        assertThat(WalkShareLayout.fitFactor(WalkShareSize(100.0, safe.height * 4.0), canvas))
            .isWithin(1e-9).of(0.25)
    }

    @Test
    fun theOptionsStandAboveTheSelectedBoxUnderOneAtTheTopAndOverOneThatFillsTheStage() {
        val stage = WalkShareSize(400.0, 700.0)
        val bar = WalkShareSize(280.0, 56.0)

        val above = WalkShareLayout.controlsCenter(WalkShareRect(30.0, 500.0, 200.0, 120.0), bar, stage)
        val under = WalkShareLayout.controlsCenter(WalkShareRect(220.0, 20.0, 150.0, 150.0), bar, stage)
        val over = WalkShareLayout.controlsCenter(WalkShareRect(20.0, 20.0, 360.0, 660.0), bar, stage)
        val wide = WalkShareLayout.controlsCenter(
            WalkShareRect(30.0, 500.0, 200.0, 120.0),
            WalkShareSize(420.0, 56.0),
            stage
        )

        assertThat(above).isEqualTo(WalkSharePoint(148.0, 500.0 - 12.0 - 28.0))
        assertThat(under).isEqualTo(WalkSharePoint(252.0, 170.0 + 12.0 + 28.0))
        assertThat(over.y).isEqualTo(350.0)
        assertThat(wide.x).isEqualTo(200.0)
    }
}
