package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WalkShareLayoutTest {
    private val canvas = WalkShareSize(width = 400.0, height = 800.0)
    private val margin = 18.0

    @Test
    fun aFirstCardHasItsFiguresBottomLeftAndItsRouteTopRightWhateverTheirSize() {
        val layout = WalkShareLayout.Standard
        val usableBottom = canvas.height * (1.0 - WalkShareLayout.WORDMARK_BAND)

        assertThat(layout.format).isEqualTo(WalkShareFormat.STORY)
        assertThat(layout.statsStyle).isEqualTo(WalkShareBoxStyle.BARE)
        assertThat(layout.routeStyle).isEqualTo(WalkShareBoxStyle.BARE)
        for (size in listOf(WalkShareSize(100.0, 60.0), WalkShareSize(240.0, 130.0))) {
            val stats = WalkShareLayout.drawnCenter(layout.stats.center, size, canvas)
            val route = WalkShareLayout.drawnCenter(layout.route.center, size, canvas)

            assertThat(stats.x - size.width / 2.0).isWithin(1e-9).of(margin)
            assertThat(stats.y + size.height / 2.0).isWithin(1e-9).of(usableBottom)
            assertThat(route.x + size.width / 2.0).isWithin(1e-9).of(canvas.width - margin)
            assertThat(route.y - size.height / 2.0).isWithin(1e-9).of(margin)
        }
    }

    @Test
    fun theRouteIsDrawnSmallerOnShorterCards() {
        val story = WalkShareArrangement.standard(WalkShareFormat.STORY).route.scale
        val portrait = WalkShareArrangement.standard(WalkShareFormat.PORTRAIT).route.scale
        val square = WalkShareArrangement.standard(WalkShareFormat.SQUARE).route.scale

        assertThat(portrait).isLessThan(story)
        assertThat(square).isLessThan(portrait)
    }

    @Test
    fun eachShapeKeepsItsOwnArrangement() {
        val moved = WalkShareLayout.Standard.withPlacement(
            WalkShareWidget.STATS,
            WalkShareWidgetPlacement(WalkSharePoint(0.4, 0.3), scale = 1.0)
        )

        val square = moved.copy(format = WalkShareFormat.SQUARE)
        assertThat(square.stats).isEqualTo(WalkShareArrangement.standard(WalkShareFormat.SQUARE).stats)
        val grownOnSquare = square.withPlacement(WalkShareWidget.ROUTE, square.route.copy(scale = 1.7))

        val story = grownOnSquare.copy(format = WalkShareFormat.STORY)
        assertThat(story.stats.center).isEqualTo(WalkSharePoint(0.4, 0.3))
        assertThat(story.route).isEqualTo(WalkShareArrangement.standard(WalkShareFormat.STORY).route)
        assertThat(grownOnSquare.square.route.scale).isEqualTo(1.7)
    }

    @Test
    fun togglingEnforcesOneToFourLimitAndMenuOrder() {
        val full = WalkShareLayout.Standard
        assertThat(full.shownStats).hasSize(WalkShareStat.MAXIMUM_SHOWN)
        assertThat(full.toggling(WalkShareStat.DESCENT)).isEqualTo(full)

        val single = full.copy(shownStats = listOf(WalkShareStat.TIME))
        assertThat(single.toggling(WalkShareStat.TIME)).isEqualTo(single)

        val two = full.copy(shownStats = listOf(WalkShareStat.TIME, WalkShareStat.DISTANCE))
        assertThat(two.toggling(WalkShareStat.ASCENT).shownStats)
            .containsExactly(WalkShareStat.DISTANCE, WalkShareStat.ASCENT, WalkShareStat.TIME)
            .inOrder()
        assertThat(two.toggling(WalkShareStat.DISTANCE).shownStats).containsExactly(WalkShareStat.TIME)
    }

    @Test
    fun theLayoutComesBackAsItWasLeft() {
        val custom = WalkShareLayout.Standard
            .copy(format = WalkShareFormat.SQUARE)
            .withPlacement(WalkShareWidget.STATS, WalkShareWidgetPlacement(WalkSharePoint(0.25, 0.75), scale = 1.4))
            .copy(
                routeStyle = WalkShareBoxStyle.CARD,
                elevationStyle = WalkShareBoxStyle.CARD,
                lineColor = WalkShareLineColor.BLACK,
                showsDate = false,
                hidden = setOf(WalkShareWidget.ROUTE)
            )

        assertThat(WalkShareLayout.decodeJsonOrStandard(custom.encodeJson())).isEqualTo(custom)
    }

    @Test
    fun nothingRememberedOrNothingReadableIsTheStandardLayout() {
        assertThat(WalkShareLayout.decodeJsonOrStandard(null)).isEqualTo(WalkShareLayout.Standard)
        assertThat(WalkShareLayout.decodeJsonOrStandard("")).isEqualTo(WalkShareLayout.Standard)
        assertThat(WalkShareLayout.decodeJsonOrStandard("not a layout")).isEqualTo(WalkShareLayout.Standard)
        assertThat(WalkShareLayout.decodeJsonOrStandard("[1, 2]")).isEqualTo(WalkShareLayout.Standard)
    }

    /**
     * A build before the card had a shape of its own stored two boxes on a card the shape of its
     * screen. Its figures and line color are still the hiker's; its boxes start over.
     */
    @Test
    fun aLayoutAnEarlierBuildRememberedKeepsItsFiguresLineColorAndBoxStyles() {
        val earlier = """
            {"stats":{"center":{"x":0.5,"y":0.27},"scale":1.0},"route":{"center":{"x":0.7,"y":0.72},"scale":1.4},
            "statsStyle":"CARD","routeStyle":"CARD","lineColor":"TRAIL",
            "shownStats":["DISTANCE","ASCENT","TIME","DATE"]}
        """.trimIndent()

        val restored = WalkShareLayout.decodeJsonOrStandard(earlier)

        // The date was one of its figures; it is printed under the trail's name now, and still printed.
        assertThat(restored.shownStats)
            .containsExactly(WalkShareStat.DISTANCE, WalkShareStat.ASCENT, WalkShareStat.TIME)
            .inOrder()
        assertThat(restored.showsDate).isTrue()
        assertThat(restored.lineColor).isEqualTo(WalkShareLineColor.TRAIL)
        assertThat(restored.format).isEqualTo(WalkShareFormat.STORY)
        assertThat(restored.story).isEqualTo(WalkShareArrangement.standard(WalkShareFormat.STORY))
        // Both are the hiker's, unlike the bare boxes a new card starts with; only placement resets.
        assertThat(restored.statsStyle).isEqualTo(WalkShareBoxStyle.CARD)
        assertThat(restored.routeStyle).isEqualTo(WalkShareBoxStyle.CARD)
    }

    /**
     * The build before the date moved under the trail's name stored it as one of the figures, and
     * had no profile box. Everything it says still holds: where its boxes sit, its styles, its
     * figures, and whether the date was printed.
     */
    @Test
    fun aLayoutTheBuildBeforeRememberedKeepsItsBoxesItsFiguresAndItsDate() {
        val withDate = """
            {"format":"PORTRAIT",
            "story":{"stats":{"center":{"x":0.0,"y":1.0},"scale":1.0},"route":{"center":{"x":1.0,"y":0.0},"scale":1.0}},
            "portrait":{"stats":{"center":{"x":0.3,"y":0.4},"scale":1.5},"route":{"center":{"x":1.0,"y":0.0},"scale":0.9}},
            "square":{"stats":{"center":{"x":0.0,"y":1.0},"scale":1.0},"route":{"center":{"x":1.0,"y":0.0},"scale":0.8}},
            "statsStyle":"CARD","routeStyle":"BARE","lineColor":"BLACK",
            "shownStats":["DISTANCE","TIME","DATE"]}
        """.trimIndent()
        val withoutDate = withDate.replace(",\"DATE\"", "")

        val restored = WalkShareLayout.decodeJsonOrStandard(withDate)

        assertThat(restored.format).isEqualTo(WalkShareFormat.PORTRAIT)
        assertThat(restored.portrait.stats).isEqualTo(WalkShareWidgetPlacement(WalkSharePoint(0.3, 0.4), 1.5))
        assertThat(restored.statsStyle).isEqualTo(WalkShareBoxStyle.CARD)
        assertThat(restored.lineColor).isEqualTo(WalkShareLineColor.BLACK)
        assertThat(restored.shownStats).containsExactly(WalkShareStat.DISTANCE, WalkShareStat.TIME).inOrder()
        assertThat(restored.showsDate).isTrue()
        // It had no profile box: the profile starts off the card, in the top left corner.
        assertThat(restored.hidden).containsExactly(WalkShareWidget.ELEVATION)
        assertThat(restored.portrait.elevation.center).isEqualTo(WalkSharePoint.Zero)
        assertThat(WalkShareLayout.decodeJsonOrStandard(withoutDate).showsDate).isFalse()
    }

    @Test
    fun aNewCardPrintsTheDateAndLeavesTheProfileOff() {
        assertThat(WalkShareLayout.Standard.showsDate).isTrue()
        assertThat(WalkShareLayout.Standard.hidden).containsExactly(WalkShareWidget.ELEVATION)
        assertThat(WalkShareStat.menuOrder).hasSize(WalkShareStat.entries.size)
    }

    @Test
    fun aHiddenBoxIsLeftOffTheCardAndComesBackWhereItWas() {
        val moved = WalkShareLayout.Standard.withPlacement(
            WalkShareWidget.ROUTE,
            WalkShareWidgetPlacement(WalkSharePoint(0.4, 0.3), scale = 1.2)
        )
        val all = WalkShareWidget.entries.toSet()

        val hidden = moved.withHidden(WalkShareWidget.ROUTE, isHidden = true)
        assertThat(hidden.shownBoxes(all)).containsExactly(WalkShareWidget.STATS)

        val back = hidden.withHidden(WalkShareWidget.ROUTE, isHidden = false)
            .withHidden(WalkShareWidget.ELEVATION, isHidden = false)
        assertThat(back.shownBoxes(all))
            .containsExactly(WalkShareWidget.ROUTE, WalkShareWidget.ELEVATION, WalkShareWidget.STATS)
            .inOrder()
        assertThat(back.route).isEqualTo(moved.route)
        // A box with nothing to draw on this card stays off it, hidden or not.
        assertThat(back.shownBoxes(setOf(WalkShareWidget.STATS))).containsExactly(WalkShareWidget.STATS)
    }

    @Test
    fun resetPutsBackANewCardInTheSameShape() {
        val arranged = WalkShareLayout.Standard
            .copy(format = WalkShareFormat.SQUARE, statsStyle = WalkShareBoxStyle.CARD, showsDate = false)
            .withPlacement(WalkShareWidget.STATS, WalkShareWidgetPlacement(WalkSharePoint(0.5, 0.5), 2.0))
            .withHidden(WalkShareWidget.ROUTE, isHidden = true)

        assertThat(arranged.reset()).isEqualTo(WalkShareLayout.Standard.copy(format = WalkShareFormat.SQUARE))
    }

    @Test
    fun theFiguresBackingDarkensOnlyAsFarAsAPicturesBrightnessNeeds() {
        val base = WalkShareLayout.BACKING_OPACITY
        assertThat(WalkShareLayout.backingOpacity(0.0)).isEqualTo(base)
        assertThat(WalkShareLayout.backingOpacity(0.4)).isEqualTo(base)
        assertThat(WalkShareLayout.backingOpacity(Double.NaN)).isEqualTo(base)
        // White brought down to the legible ground: 1 - 0.38 / 1.
        assertThat(WalkShareLayout.backingOpacity(1.0)).isWithin(1e-9).of(1.0 - WalkShareScrim.LEGIBLE_GROUND)
        val brightSky = 0.8
        val tinted = brightSky * (1.0 - WalkShareLayout.backingOpacity(brightSky))
        assertThat(tinted).isWithin(1e-9).of(WalkShareScrim.LEGIBLE_GROUND)
    }

    @Test
    fun aRememberedValueOutsideTheRulesIsBroughtBackInsideThem() {
        val invalid = WalkShareLayout.Standard.copy(
            story = WalkShareLayout.Standard.story.copy(
                route = WalkShareWidgetPlacement(WalkSharePoint(4.0, -2.0), scale = 40.0)
            ),
            square = WalkShareLayout.Standard.square.copy(
                stats = WalkShareWidgetPlacement(WalkSharePoint(0.5, 0.5), scale = 0.0)
            ),
            shownStats = emptyList()
        )

        val restored = WalkShareLayout.decodeJsonOrStandard(invalid.encodeJson())

        assertThat(restored.story.route.scale).isEqualTo(WalkShareWidgetPlacement.MAX_SCALE)
        assertThat(restored.story.route.center).isEqualTo(WalkSharePoint(1.0, 0.0))
        assertThat(restored.square.stats.scale).isEqualTo(WalkShareWidgetPlacement.MIN_SCALE)
        assertThat(restored.shownStats).isEqualTo(WalkShareStat.defaultShown)
    }

    @Test
    fun theLineColorsAreOfferedWhiteTrailBlack() {
        assertThat(WalkShareLineColor.pickerOrder)
            .containsExactly(WalkShareLineColor.WHITE, WalkShareLineColor.TRAIL, WalkShareLineColor.BLACK)
            .inOrder()
    }
}
