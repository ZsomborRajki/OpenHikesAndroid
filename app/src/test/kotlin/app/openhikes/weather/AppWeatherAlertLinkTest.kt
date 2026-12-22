package app.openhikes.weather

import android.app.Application
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.WeatherAlertOrigin
import app.openhikes.core.testing.WeatherTestFixtures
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
    private val storm = OpenedWeatherWarning(
        alert = WeatherTestFixtures.severeAlert("urn:oid:2.49.storm", endsAtEpochMillis = 1_750_003_600_000L),
        origin = WeatherAlertOrigin(WeatherTestFixtures.THUMSEE_COORDINATE, WeatherTestFixtures.DEFAULT_NOW_MILLIS),
        placeName = "Thumsee"
    )
    private val flood = storm.copy(alert = WeatherTestFixtures.severeAlert("urn:oid:2.49.flood"))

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
        val spoiled = Intent(link.openIntent(storm).savedIntent()).apply {
            extras?.keySet().orEmpty().forEach { putExtra(it, "storm") }
        }
        assertThat(spoiled.openedWeatherWarning()).isNull()
    }
}
