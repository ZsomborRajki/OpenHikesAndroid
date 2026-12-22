package app.openhikes.wear.follow

import android.content.Context
import android.os.VibrationEffect
import android.os.VibratorManager
import app.openhikes.core.common.HikeClock
import app.openhikes.core.model.JunctionCue
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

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
 *
 * Android lets an app's newest vibration replace the one it is playing, so whatever else the watch
 * app taps goes through [unlessWarning]: a warning is never cut short.
 */
@Singleton
class VibratorWristTapper @Inject constructor(
    @ApplicationContext private val context: Context,
    private val clock: HikeClock
) : WristTapper {
    /** When the last warning has been played and felt as one, on the clock that never jumps. */
    private var warnsUntilMillis = 0L

    @Synchronized
    override fun tap(cue: JunctionCue) {
        val vibrator = context.getSystemService(VibratorManager::class.java)?.defaultVibrator ?: return
        if (!vibrator.hasVibrator()) return
        val timings = if (cue.isImminent) IMMINENT_TIMINGS else AHEAD_TIMINGS
        vibrator.vibrate(VibrationEffect.createWaveform(timings, NO_REPEAT))
        warnsUntilMillis = clock.monotonicMillis() + timings.sum() + SETTLE_MILLIS
    }

    /** Runs [tap], or drops it while a warning plays, or has only just: it would feel like one more pulse. */
    @Synchronized
    fun unlessWarning(tap: () -> Unit) {
        if (clock.monotonicMillis() >= warnsUntilMillis) tap()
    }

    private companion object {
        val AHEAD_TIMINGS = longArrayOf(0L, 90L, 110L, 90L)
        val IMMINENT_TIMINGS = longArrayOf(0L, 220L, 140L, 220L, 140L, 220L)
        const val NO_REPEAT = -1

        /** Well over the pause between two pulses of a warning. */
        const val SETTLE_MILLIS = 400L
    }
}
