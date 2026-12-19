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

    private fun render(
        content: PhoneRecordingTileContent,
        primaryId: String?,
        on: DeviceParametersBuilders.DeviceParameters = device
    ): String {
        val openApp = clickable(id = "open")
        val primary = primaryId?.let { clickable(action = loadAction(), id = it) }
        val element = materialScope(context, on, allowDynamicTheme = false) {
            phoneRecordingTileLayout(content = content, openApp = openApp, primary = primary)
        }
        return LayoutElementBuilders.Layout.fromLayoutElement(element).toByteArray().decodeToString()
    }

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
                isClockRunning = true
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
            isClockRunning = true
        )

        val roomy = render(content, primaryId = "pause:token", on = watch(SMALL_WATCH_DP, fontScale = 1f))
        val cramped = render(content, primaryId = "pause:token", on = watch(SMALL_WATCH_DP, LARGEST_FONT_SCALE))

        assertThat(roomy).contains("5.2 km · Kienbergklamm to Thumsee")
        assertThat(cramped).contains("5.2 km")
        assertThat(cramped).doesNotContain("Kienbergklamm")
    }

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
                isClockRunning = false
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
    }
}
