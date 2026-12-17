package app.openhikes.wear.follow

import android.content.Context
import android.os.VibrationEffect
import android.os.VibratorManager
import app.openhikes.core.model.JunctionCue
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * A junction warning felt on the wrist.
 */
fun interface WristTapper {
    fun tap(cue: JunctionCue)
}

/**
 * Taps with the watch's vibrator: two short pulses for a junction ahead, three longer ones at it.
 * The same for every turn; the screen says which way. The phone speaks its warnings; the watch
 * taps, because a tap is felt under a sleeve and a voice from a wrist is not wanted.
 */
class VibratorWristTapper @Inject constructor(@ApplicationContext private val context: Context) : WristTapper {
    override fun tap(cue: JunctionCue) {
        val vibrator = context.getSystemService(VibratorManager::class.java)?.defaultVibrator ?: return
        if (!vibrator.hasVibrator()) return
        val timings = if (cue.isImminent) IMMINENT_TIMINGS else AHEAD_TIMINGS
        vibrator.vibrate(VibrationEffect.createWaveform(timings, NO_REPEAT))
    }

    private companion object {
        val AHEAD_TIMINGS = longArrayOf(0L, 90L, 110L, 90L)
        val IMMINENT_TIMINGS = longArrayOf(0L, 220L, 140L, 220L, 140L, 220L)
        const val NO_REPEAT = -1
    }
}
