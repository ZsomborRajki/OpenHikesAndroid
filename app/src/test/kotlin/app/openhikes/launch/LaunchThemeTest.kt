package app.openhikes.launch

import android.content.ComponentName
import android.content.Context
import android.graphics.Color
import android.view.ContextThemeWrapper
import androidx.annotation.ColorRes
import androidx.test.core.app.ApplicationProvider
import app.openhikes.MainActivity
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class LaunchThemeTest {
    @Test
    @Config(qualifiers = "+night")
    fun darkModeUsesTheDarkSurfaceForTheSplashAndFirstWindow() {
        assertLaunchBackground(android.R.color.system_surface_dark)
    }

    @Test
    @Config(qualifiers = "+notnight")
    fun lightModeUsesTheLightSurfaceForTheSplashAndFirstWindow() {
        assertLaunchBackground(android.R.color.system_surface_light)
    }

    private fun assertLaunchBackground(@ColorRes surface: Int) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val activity = ComponentName(context, MainActivity::class.java)
        val theme = context.packageManager.getActivityInfo(activity, 0).themeResource
        val launch = ContextThemeWrapper(context, theme)
        val expected = context.getColor(surface)
        val backgrounds = intArrayOf(android.R.attr.windowBackground, android.R.attr.windowSplashScreenBackground)
        launch.obtainStyledAttributes(backgrounds).use { colors ->
            assertThat(colors.getColor(0, Color.TRANSPARENT)).isEqualTo(expected)
            assertThat(colors.getColor(1, Color.TRANSPARENT)).isEqualTo(expected)
        }
    }
}
