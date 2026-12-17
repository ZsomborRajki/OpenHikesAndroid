package app.openhikes.core.testing

import app.openhikes.core.common.RecordingTimeOfDay
import app.openhikes.core.common.RecordingTitleWords

/**
 * The English sentences of `values/strings.xml` (`recording_title_*` in `:core:location`), for
 * tests that run without Android resources. `AndroidRecordingTitleWordsTest` keeps the two in step.
 */
object EnglishRecordingTitleWords : RecordingTitleWords {
    override fun timeOfDay(timeOfDay: RecordingTimeOfDay, day: String): String = when (timeOfDay) {
        RecordingTimeOfDay.MORNING -> "Morning Hike – $day"
        RecordingTimeOfDay.AFTERNOON -> "Afternoon Hike – $day"
        RecordingTimeOfDay.EVENING -> "Evening Hike – $day"
        RecordingTimeOfDay.OTHER -> "Hike – $day"
    }

    override fun placeAndDay(place: String, day: String): String = "$place – $day"

    override fun townTrailAndDay(town: String, trail: String, day: String): String = "$town – $trail – $day"

    override fun loop(trail: String): String = "$trail Loop"
}
