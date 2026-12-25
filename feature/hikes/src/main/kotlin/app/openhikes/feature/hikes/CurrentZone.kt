package app.openhikes.feature.hikes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import java.time.ZoneId

/** The phone's time zone, read again when it changes, so that times on an open screen move with a traveler. */
@Composable
internal fun rememberCurrentZone(): ZoneId {
    var zoneId by remember { mutableStateOf(ZoneId.systemDefault()) }
    TimeChangeEffect(onTimeChanged = { zoneId = ZoneId.systemDefault() })
    return zoneId
}
