package app.openhikes.wear.record

import android.icu.util.LocaleData
import android.icu.util.ULocale
import app.openhikes.core.model.DistanceUnit
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.trail.WatchTrailRepository
import javax.inject.Inject

/**
 * The unit the watch shows its own walk in. The watch has no setting of its own: it takes the
 * phone's, as the last trail or reading the phone sent carries it.
 */
fun interface WatchDistanceUnitSource {
    fun current(): DistanceUnit
}

/**
 * The phone's unit from the newest kept trail, else from the phone's last reading, else the one
 * the watch's own region measures in (miles in the United States, Liberia and Myanmar).
 */
class PhoneDistanceUnitSource @Inject constructor(
    private val trails: WatchTrailRepository,
    private val phone: PhoneRecordingRepository
) : WatchDistanceUnitSource {
    override fun current(): DistanceUnit =
        trails.shelf.value?.trails?.maxByOrNull { it.sentAtEpochMillis }?.distanceUnit
            ?: phone.state.value.held?.recording?.distanceUnit
            ?: regionUnit()

    private fun regionUnit(): DistanceUnit =
        if (LocaleData.getMeasurementSystem(ULocale.getDefault()) == LocaleData.MeasurementSystem.US) {
            DistanceUnit.IMPERIAL
        } else {
            DistanceUnit.METRIC
        }
}
