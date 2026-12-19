package app.openhikes.core.data

import android.content.Context
import android.text.format.DateFormat
import app.openhikes.core.common.HikeTitleWords
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * [HikeTitleWords] read from this module's string resources, in the app's language at the moment a
 * hike is named: when a drawn trail is saved, a GPX file is imported, a backup is restored, or a
 * hike recorded on the watch arrives. Also
 * what the trail maker offers as the name it will save, so the two agree.
 */
class AndroidHikeTitleWords(private val context: Context) : HikeTitleWords {
    override fun drawnTrail(madeOn: String): String = context.getString(R.string.hike_title_drawn_trail, madeOn)

    override fun track(number: Int): String = context.getString(R.string.hike_title_track, number)

    override fun fileTrack(stem: String, number: Int): String =
        context.getString(R.string.hike_title_file_track, stem, number)

    override fun importedHike(): String = context.getString(R.string.hike_title_imported)

    override fun restoredHike(): String = context.getString(R.string.hike_title_restored)

    override fun watchHike(recordedOn: String): String = context.getString(R.string.hike_title_watch_hike, recordedOn)

    override fun formatDateTime(epochMillis: Long, zoneId: ZoneId, locale: Locale): String {
        val skeleton = if (DateFormat.is24HourFormat(context)) "yMMMdHm" else "yMMMdhm"
        val pattern = DateFormat.getBestDateTimePattern(locale, skeleton)
        return DateTimeFormatter.ofPattern(pattern, locale)
            .withZone(zoneId)
            .format(Instant.ofEpochMilli(epochMillis))
    }
}
