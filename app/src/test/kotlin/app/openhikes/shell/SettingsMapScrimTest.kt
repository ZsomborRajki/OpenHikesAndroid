package app.openhikes.shell

import android.graphics.Insets
import android.view.View
import android.view.WindowInsets
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.designsystem.theme.mapSheetSurface
import app.openhikes.core.model.MapStyleId
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What lies behind the status bar beside Settings, whose icons are the panel's: dark in the light theme. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsMapScrimTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var insetsView: View
    private var panel = Color.Unspecified

    @Test
    fun aDarkMapBesideALightPanelIsCoveredBehindTheStatusBarAlone() {
        val picture = show(MapStyleId.OPENHIKES_DARK)

        assertThat(picture[picture.width / 2, STATUS_BAR_PX - 1]).isEqualTo(panel)
        assertThat(picture[picture.width / 2, STATUS_BAR_PX + 1]).isNotEqualTo(panel)
    }

    @Test
    fun aLightMapBesideALightPanelIsDimmedToTheTop() {
        val picture = show(MapStyleId.OPENHIKES)

        assertThat(picture[picture.width / 2, 0]).isEqualTo(picture[picture.width / 2, STATUS_BAR_PX + 1])
    }

    @Test
    @Config(qualifiers = "+night")
    fun aLightMapBesideADarkPanelIsCoveredBehindTheStatusBarToo() {
        // Terrain is drawn light in either theme.
        val picture = show(MapStyleId.OPENHIKES_TERRAIN)

        assertThat(picture[picture.width / 2, STATUS_BAR_PX - 1]).isEqualTo(panel)
    }

    private fun show(mapStyleId: String): PixelMap {
        composeRule.setContent {
            val view = LocalView.current
            SideEffect { insetsView = view }
            OpenHikesTheme(dynamicColor = false) {
                panel = MaterialTheme.colorScheme.mapSheetSurface
                Box(modifier = Modifier.fillMaxSize().background(Color.Gray).testTag(MAP)) {
                    SettingsMapScrim(isVisible = true, mapStyleId = mapStyleId)
                }
            }
        }
        composeRule.runOnIdle {
            insetsView.dispatchApplyWindowInsets(
                WindowInsets.Builder()
                    .setInsets(WindowInsets.Type.statusBars(), Insets.of(0, STATUS_BAR_PX, 0, 0))
                    .build()
            )
        }
        composeRule.waitForIdle()
        return composeRule.onNodeWithTag(MAP).captureToImage().toPixelMap()
    }

    private companion object {
        const val MAP = "map"
        const val STATUS_BAR_PX = 40
    }
}
