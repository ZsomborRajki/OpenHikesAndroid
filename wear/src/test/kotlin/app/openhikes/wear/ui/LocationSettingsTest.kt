package app.openhikes.wear.ui

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.IntentFilter
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** [openLocationSettings] on watches that have the Location screen, only the settings, or neither. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class LocationSettingsTest {
    private val application: Application = ApplicationProvider.getApplicationContext()
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    @Before
    fun refuseScreensTheWatchDoesNotHave() {
        shadowOf(application).checkActivities(true)
    }

    private fun install(action: String) {
        val component = ComponentName("com.example.watch.settings", action)
        shadowOf(application.packageManager).apply {
            addActivityIfNotPresent(component)
            addIntentFilterForActivity(component, IntentFilter(action).apply { addCategory(CATEGORY_DEFAULT) })
        }
    }

    @Test
    fun theLocationScreenOpensInTheAppsOwnTaskSoBackReturnsToIt() {
        install(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
        install(Settings.ACTION_SETTINGS)

        activity.openLocationSettings()

        val started = shadowOf(activity).nextStartedActivity
        assertThat(started.action).isEqualTo(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
        assertThat(started.flags).isEqualTo(0)
        assertThat(shadowOf(activity).nextStartedActivity).isNull()
    }

    @Test
    fun aWatchWithoutThatScreenOpensItsSettings() {
        install(Settings.ACTION_SETTINGS)

        activity.openLocationSettings()

        assertThat(shadowOf(activity).nextStartedActivity.action).isEqualTo(Settings.ACTION_SETTINGS)
    }

    @Test
    fun aWatchWithNeitherStaysWhereItIs() {
        activity.openLocationSettings()

        assertThat(shadowOf(activity).nextStartedActivity).isNull()
    }

    private companion object {
        const val CATEGORY_DEFAULT = "android.intent.category.DEFAULT"
    }
}
