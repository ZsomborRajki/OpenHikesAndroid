package app.openhikes.core.location

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeReminder
import app.openhikes.core.model.HikeReminderKind
import app.openhikes.core.model.HikeReminderPayload
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import java.util.Locale
import java.util.TimeZone
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HikeReminderFormatterTest {
    private val phoneZone = TimeZone.getDefault()

    @After
    fun restorePhoneZone() {
        TimeZone.setDefault(phoneZone)
    }

    /** A dusk the phone worked out itself comes with no zone of the trail's. */
    @Test
    fun aDuskWithNoZoneIsToldByThePhonesClockAndOneWithAZoneByTheTrails() {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Vienna"))

        assertThat(bodyIn(timeZoneId = null)).isEqualTo(
            "At your pace you’ll reach the end of Ridge Loop around 19:30, and it’s dark from 18:52."
        )
        assertThat(bodyIn(timeZoneId = "Europe/London")).isEqualTo(
            "At your pace you’ll reach the end of Ridge Loop around 18:30, and it’s dark from 17:52."
        )
    }

    private fun bodyIn(timeZoneId: String?): String = HikeReminderFormatter.format(
        context = ApplicationProvider.getApplicationContext<Context>(),
        reminder = HikeReminder(
            kind = HikeReminderKind.AFTER_DARK,
            payload = HikeReminderPayload.AfterDark(
                hikeId = HikeId("ridge"),
                trailTitle = "Ridge Loop",
                finishAtEpochMillis = Instant.parse("2026-10-15T17:30:00Z").toEpochMilli(),
                civilDuskEpochMillis = Instant.parse("2026-10-15T16:52:00Z").toEpochMilli()
            )
        ),
        distanceUnit = DistanceUnit.METRIC,
        timeZoneId = timeZoneId,
        locale = Locale.US,
        is24Hour = true
    ).body
}
