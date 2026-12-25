package app.openhikes.wear.link

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow

/**
 * One of the phone's switches, kept as [KeptPhoneSetting] says. [isOnUnlessTold] until the phone has
 * said otherwise, which is how the phone's own switch starts, so a phone app from before it told the
 * watch leaves the watch as that phone would be.
 *
 * What is kept is one empty file, [changedMarker], there only while the switch is not [isOnUnlessTold].
 */
abstract class KeptPhoneSwitch(
    private val changedMarker: File,
    private val isOnUnlessTold: Boolean,
    ioDispatcher: CoroutineDispatcher,
    scope: CoroutineScope
) : KeptPhoneSetting<Boolean>(ioDispatcher, scope) {
    /** The switch now, and again each time it is turned. */
    open fun isOn(): Flow<Boolean> = setting()

    override fun readKept(): Boolean = changedMarker.exists() != isOnUnlessTold

    override fun keep(value: Boolean) {
        if (value == isOnUnlessTold) {
            Files.deleteIfExists(changedMarker.toPath())
        } else {
            changedMarker.createNewFile()
        }
    }
}
