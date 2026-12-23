package app.openhikes.feature.hikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import java.time.ZoneId
import java.util.TimeZone
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CurrentZoneTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val hostZone = TimeZone.getDefault()

    @After
    fun restoreHostZone() = TimeZone.setDefault(hostZone)

    @Test
    fun anOpenScreenMovesToTheZoneTheHikerTraveledTo() {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Budapest"))
        val zones = mutableListOf<ZoneId>()
        composeRule.setContent { zones += rememberCurrentZone() }
        composeRule.waitForIdle()

        broadcast(Intent.ACTION_TIME_TICK)
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
        broadcast(Intent.ACTION_TIMEZONE_CHANGED)

        // The minute's tick runs nothing again: the zone is still the one it was.
        assertThat(zones).containsExactly(ZoneId.of("Europe/Budapest"), ZoneId.of("Asia/Tokyo")).inOrder()
    }

    private fun broadcast(action: String) {
        ApplicationProvider.getApplicationContext<Context>().sendBroadcast(Intent(action))
        composeRule.waitForIdle()
    }
}
