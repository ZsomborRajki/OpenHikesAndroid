package app.openhikes.wear.record

import android.content.Context
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.model.WatchPhoneSettings
import app.openhikes.wear.link.KeptPhoneSwitch
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow

/**
 * Whether a walk the watch records pauses by itself when the hiker stops. The watch has no setting
 * of its own: it follows the phone's Auto-Pause switch.
 */
fun interface WatchAutoPauseSwitch {
    /** The switch now, and again each time it is turned. */
    fun isOn(): Flow<Boolean>
}

/** The phone's Auto-Pause switch as the watch keeps it ([KeptPhoneSwitch]): on until the phone says otherwise. */
@Singleton
class PhoneAutoPauseSwitch internal constructor(
    offMarker: File,
    ioDispatcher: CoroutineDispatcher,
    scope: CoroutineScope
) : KeptPhoneSwitch(offMarker, isOnUnlessTold = true, ioDispatcher, scope),
    WatchAutoPauseSwitch {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        @ApplicationScope scope: CoroutineScope
    ) : this(File(context.noBackupFilesDir, OFF_MARKER), ioDispatcher, scope)

    override fun isOn(): Flow<Boolean> = super.isOn()

    override fun readFrom(settings: WatchPhoneSettings): Boolean = settings.autoPauseEnabled

    private companion object {
        const val OFF_MARKER = "auto-pause-off"
    }
}
