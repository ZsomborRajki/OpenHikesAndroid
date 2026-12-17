package app.openhikes.core.location

import android.content.Context
import app.openhikes.core.common.RecordingTimeOfDay
import app.openhikes.core.common.RecordingTitleWords
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [RecordingTitleWords] read from this module's string resources, in the app's language at the
 * moment a name is made: a draft's name at Start, the name offered at Stop.
 */
@Singleton
class AndroidRecordingTitleWords @Inject constructor(@ApplicationContext private val context: Context) :
    RecordingTitleWords {
    override fun timeOfDay(timeOfDay: RecordingTimeOfDay, day: String): String = context.getString(
        when (timeOfDay) {
            RecordingTimeOfDay.MORNING -> R.string.recording_title_morning
            RecordingTimeOfDay.AFTERNOON -> R.string.recording_title_afternoon
            RecordingTimeOfDay.EVENING -> R.string.recording_title_evening
            RecordingTimeOfDay.OTHER -> R.string.recording_title_other
        },
        day
    )

    override fun placeAndDay(place: String, day: String): String =
        context.getString(R.string.recording_title_place_day, place, day)

    override fun townTrailAndDay(town: String, trail: String, day: String): String =
        context.getString(R.string.recording_title_town_trail_day, town, trail, day)

    override fun loop(trail: String): String = context.getString(R.string.recording_title_loop, trail)
}
