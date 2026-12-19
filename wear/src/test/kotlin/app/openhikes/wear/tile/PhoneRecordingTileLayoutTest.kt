package app.openhikes.wear.tile

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.material3.materialScope
import androidx.wear.protolayout.modifiers.clickable
import androidx.wear.protolayout.modifiers.loadAction
import app.openhikes.core.model.WatchRecordingAction
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w227dp-h227dp-round-watch")
class PhoneRecordingTileLayoutTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private val device = watch(WATCH_DP, fontScale = 1f)

    private fun watch(dp: Int, fontScale: Float) = DeviceParametersBuilders.DeviceParameters.Builder()
        .setScreenWidthDp(dp)
        .setScreenHeightDp(dp)
        .setScreenDensity(2f)
        .setFontScale(fontScale)
        .setScreenShape(DeviceParametersBuilders.SCREEN_SHAPE_ROUND)
        .build()

    private fun build(
        content: PhoneRecordingTileContent,
        primaryId: String?,
        on: DeviceParametersBuilders.DeviceParameters = device
    ): LayoutElementBuilders.LayoutElement {
        val openApp = clickable(id = "open")
        val primary = primaryId?.let { clickable(action = loadAction(), id = it) }
        return materialScope(context, on, allowDynamicTheme = false) {
            phoneRecordingTileLayout(content = content, openApp = openApp, primary = primary)
        }
    }

    private fun render(
        content: PhoneRecordingTileContent,
        primaryId: String?,
        on: DeviceParametersBuilders.DeviceParameters = device
    ): String = LayoutElementBuilders.Layout.fromLayoutElement(build(content, primaryId, on))
        .toByteArray()
        .decodeToString()

    @Test
    fun anActiveHikeDrawsItsFiguresAndAOneUsePauseButton() {
        val layout = render(
            PhoneRecordingTileContent(
                title = "On your phone",
                headline = "1 h 06 min",
                detail = "5.4 km",
                trail = "Rinnkendlsteig",
                primaryAction = WatchRecordingAction.PAUSE,
                primaryLabel = "Pause",
                primaryDescription = "Pause recording on your phone",
                isClockRunning = true,
                spoken = "Recording on your phone, 1 hour 6 minutes, 5.4 kilometers, Rinnkendlsteig"
            ),
            primaryId = "pause:token"
        )

        assertThat(layout).contains("On your phone")
        assertThat(layout).contains("1 h 06 min")
        assertThat(layout).contains("5.4 km · Rinnkendlsteig")
        assertThat(layout).contains("Pause recording on your phone")
        assertThat(layout).contains("pause:token")
    }

    @Test
    fun aTrailsNameShowsOnlyWhereTheWholeLineFits() {
        val content = PhoneRecordingTileContent(
            title = "On watch",
            headline = "1 h 02 min",
            detail = "5.2 km",
            trail = "Kienbergklamm to Thumsee",
            primaryAction = WatchRecordingAction.PAUSE,
            primaryLabel = "Pause",
            primaryDescription = "Pause recording on this watch",
            isClockRunning = true,
            spoken = "Recording on this watch, 1 hour 2 minutes, 5.2 kilometers, Kienbergklamm to Thumsee"
        )

        val roomy = build(content, primaryId = "pause:token", on = watch(SMALL_WATCH_DP, fontScale = 1f))
        val cramped = build(content, primaryId = "pause:token", on = watch(SMALL_WATCH_DP, LARGEST_FONT_SCALE))

        assertThat(roomy.drawnTexts()).contains("5.2 km · Kienbergklamm to Thumsee")
        assertThat(cramped.drawnTexts()).contains("5.2 km")
        assertThat(cramped.drawnTexts().joinToString()).doesNotContain("Kienbergklamm")
        // What the screen has no room to draw, TalkBack still reads.
        assertThat(cramped.describedAround("5.2 km")?.description).isEqualTo(content.spoken)
    }

    /**
     * The renderer reads out only an element with a description of its own, and the primary layout
     * gives none to its main slot: the clock and the detail line are read through the one
     * description of the column that holds them, the title only within it, and the button on its own.
     */
    @Test
    fun theMainSlotIsReadOnceAndTheButtonOnItsOwn() {
        val element = build(RECORDING, primaryId = "pause:token")
        val described = element.tileNodes().filter { it.element.description != null }.toList()
        val button = described.single { it.element.modifiersOrNull?.clickable?.id == "pause:token" }
        val main = checkNotNull(element.describedAround(RECORDING.headline))

        assertThat(main.description).isEqualTo(RECORDING.spoken)
        assertThat(element.describedAround(RECORDING.detail + TileDetailLine.SEPARATOR + RECORDING.trail)?.description)
            .isEqualTo(RECORDING.spoken)
        assertThat(main).isInstanceOf(LayoutElementBuilders.Column::class.java)
        // The stop TalkBack reads opens the app, as a tap outside the button does.
        assertThat(main.modifiersOrNull?.clickable?.id).isEqualTo("open")
        assertThat(element.describedAround(RECORDING.title)).isNull()
        assertThat(button.element.description).isEqualTo(RECORDING.primaryDescription)
        assertThat(button.ancestors.mapNotNull { it.description }).isEmpty()
        assertThat(described.map { it.element.description })
            .containsExactly(RECORDING.spoken, RECORDING.primaryDescription)
    }

    /**
     * The numbers [TileDetailLine] copies from protolayout-material3, read back from the layout the
     * tile builds: the detail line is Body Small, 12 sp tracked 0.4 sp, and its room is the screen
     * less the main slot's side margins, so a library update that changes them fails here.
     */
    @Test
    fun theDetailLineIsTheTypeAndRoomTheEstimateAssumes() {
        for (dp in listOf(SMALL_WATCH_DP, WATCH_DP)) {
            val element = materialScope(context, watch(dp, fontScale = 1f), allowDynamicTheme = false) {
                phoneRecordingTileLayout(content = RECORDING, openApp = clickable(id = "open"), primary = null)
            }
            val (detail, ancestors) = checkNotNull(textWithAncestors(element, RECORDING.detail!!))
            val sideMargins = ancestors.sumOf { ancestor ->
                val padding = ancestor.paddingOrNull()
                ((padding?.start?.value ?: 0f) + (padding?.end?.value ?: 0f)).toDouble()
            }
            val fontStyle = checkNotNull(detail.fontStyle)
            val room = TileDetailLine.roomDp(TileScreen(dp.toFloat(), fontScale = 1f)).toDouble()

            assertThat(dp - sideMargins).isWithin(ROUNDING_DP).of(room)
            assertThat(fontStyle.size?.value).isEqualTo(TileDetailLine.BODY_SMALL_SIZE_SP)
            assertThat(checkNotNull(fontStyle.letterSpacing).value * TileDetailLine.BODY_SMALL_SIZE_SP)
                .isWithin(ROUNDING_SP)
                .of(TileDetailLine.BODY_SMALL_TRACKING_SP)
            assertThat(detail.maxLines?.value).isEqualTo(TileDetailLine.MAX_LINES)
        }
    }

    /** The text whose value starts with [prefix] in [element], and the elements around it, outermost first. */
    private fun textWithAncestors(
        element: LayoutElementBuilders.LayoutElement,
        prefix: String
    ): Pair<LayoutElementBuilders.Text, List<LayoutElementBuilders.LayoutElement>>? = element.tileNodes()
        .firstOrNull { (it.element as? LayoutElementBuilders.Text)?.text?.value?.startsWith(prefix) == true }
        ?.let { it.element as LayoutElementBuilders.Text to it.ancestors }

    private fun LayoutElementBuilders.LayoutElement.paddingOrNull() = modifiersOrNull?.padding

    @Test
    fun withoutAHikeTheButtonOpensTheApp() {
        val layout = render(
            PhoneRecordingTileContent(
                title = "No hike on your phone",
                headline = "Start recording in OpenHikes on your phone, and it’ll show up here.",
                detail = null,
                primaryAction = null,
                primaryLabel = "Open",
                primaryDescription = "Open",
                isClockRunning = false,
                spoken = "OpenHikes, Start recording in OpenHikes on your phone, and it’ll show up here."
            ),
            primaryId = null
        )

        assertThat(layout).contains("No hike on your phone")
        assertThat(layout).doesNotContain("pause:")
        assertThat(layout).contains("open")
    }

    private companion object {
        const val WATCH_DP = 227
        const val SMALL_WATCH_DP = 192
        const val LARGEST_FONT_SCALE = 1.24f
        const val ROUNDING_DP = 0.01
        const val ROUNDING_SP = 0.001f

        val RECORDING = PhoneRecordingTileContent(
            title = "On watch",
            headline = "1 h 02 min",
            detail = "5.2 km",
            trail = "Thumsee Loop",
            primaryAction = WatchRecordingAction.PAUSE,
            primaryLabel = "Pause",
            primaryDescription = "Pause recording on this watch",
            isClockRunning = true,
            spoken = "Recording on this watch, 1 hour 2 minutes, 5.2 kilometers, Thumsee Loop"
        )
    }
}
