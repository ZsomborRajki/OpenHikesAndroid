package app.openhikes.weather

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import app.openhikes.MainActivity
import app.openhikes.core.map.MapFocusGate
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Where a tap on a severe-weather notification lands: hands the warning to [MainActivity] through
 * [WeatherWarningRelay], brings the app to the front, and closes before it is ever drawn.
 *
 * It is not exported, so only OpenHikes's own notification reaches it. That matters because the
 * intent carries the warning the forecast then shows, and opening one keeps it from being announced
 * again: were it an extra of the exported [MainActivity], any app could make up a storm warning, or
 * silence one the hiker has never seen. It starts, stops and discards nothing.
 */
@AndroidEntryPoint
class WeatherWarningActivity : ComponentActivity() {
    @Inject
    lateinit var relay: WeatherWarningRelay

    @Inject
    lateinit var mapFocusGate: MapFocusGate

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent?.openedWeatherWarning()?.let { warning ->
            // The hiker's newest choice from here on, not only once the forecast is up: a location
            // question this tap closed must not come back over it.
            mapFocusGate.noteChoice()
            relay.post(warning)
        }
        startActivity(
            Intent(this, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            )
        )
        finish()
    }
}
