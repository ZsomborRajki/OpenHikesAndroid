package app.openhikes.wear.record

import android.content.Context
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import app.openhikes.wear.follow.VibratorWristTapper
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** What became of the watch's own recording, as the wrist is told of it. */
enum class RecordingTap { STARTED, PAUSED, RESUMED, STOPPED }

/**
 * Confirms on the wrist that the watch's recording started, paused, resumed, or stopped. When it
 * taps is [WatchRecorder]'s to say.
 */
fun interface RecordingWristTapper {
    fun tap(tap: RecordingTap)
}

/**
 * Taps with the watch's vibrator, once: short for a hike that records from now on, longer for one
 * that does not, so a hiker who meant to pause and pressed twice can tell without looking. A junction
 * warning is two or three pulses ([VibratorWristTapper]), and a tap that would fall into one is left
 * out: the turn matters more, and the screen says what became of the hike.
 *
 * It is feedback on a button, not an alert, so it is marked as touch: the system leaves it out for a
 * hiker who turned touch feedback off, and plays it with the screen off because the recording's
 * foreground service is running then.
 */
class VibratorRecordingWristTapper @Inject constructor(
    @ApplicationContext private val context: Context,
    private val junctions: VibratorWristTapper
) : RecordingWristTapper {
    override fun tap(tap: RecordingTap) {
        val vibrator = context.getSystemService(VibratorManager::class.java)?.defaultVibrator ?: return
        if (!vibrator.hasVibrator()) return
        val millis = when (tap) {
            RecordingTap.STARTED, RecordingTap.RESUMED -> RECORDS_MILLIS
            RecordingTap.PAUSED, RecordingTap.STOPPED -> STANDS_STILL_MILLIS
        }
        junctions.unlessWarning {
            vibrator.vibrate(
                VibrationEffect.createOneShot(millis, VibrationEffect.DEFAULT_AMPLITUDE),
                VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH)
            )
        }
    }

    private companion object {
        const val RECORDS_MILLIS = 60L
        const val STANDS_STILL_MILLIS = 150L
    }
}
