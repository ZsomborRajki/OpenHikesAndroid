package app.openhikes.weather

import android.app.Application
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.WeatherAlertSeverity
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AppWeatherAlertLinkTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val link = AppWeatherAlertLink(context)
    private val storm = OpenedWeatherWarning("urn:oid:2.49.storm", WeatherAlertSeverity.SEVERE)
    private val flood = OpenedWeatherWarning("urn:oid:2.49.flood", WeatherAlertSeverity.EXTREME)

    private fun PendingIntent.savedIntent(): Intent = shadowOf(this).savedIntent

    @Test
    fun aTapGoesToAnActivityNoOtherAppCanReach() {
        val open = link.openIntent(storm)
        val target = ComponentName(context, WeatherWarningActivity::class.java)

        assertThat(open.isActivity).isTrue()
        assertThat(open.isImmutable).isTrue()
        assertThat(open.savedIntent().component).isEqualTo(target)
        assertThat(context.packageManager.getActivityInfo(target, 0).exported).isFalse()
        assertThat(link.smallIcon).isEqualTo(OpenHikesIcons.Hiking)
    }

    @Test
    fun eachWarningKeepsItsOwnIntent() {
        val first = link.openIntent(storm)
        val second = link.openIntent(flood)

        assertThat(second).isNotEqualTo(first)
        assertThat(first.savedIntent().openedWeatherWarning()).isEqualTo(storm)
        assertThat(second.savedIntent().openedWeatherWarning()).isEqualTo(flood)
    }

    @Test
    fun anIntentWithoutAUsableWarningNamesNone() {
        assertThat(Intent().openedWeatherWarning()).isNull()
        assertThat(link.openIntent(storm.copy(id = " ")).savedIntent().openedWeatherWarning()).isNull()
    }
}
