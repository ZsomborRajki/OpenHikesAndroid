package app.openhikes.wear.follow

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
 * Whether the watch taps the wrist before each junction of the trail it follows. The watch has no
 * setting of its own: it follows the phone's Junction Warnings switch.
 */
fun interface WatchJunctionWarningsSwitch {
    /** The switch now, and again each time it is turned. */
    fun isOn(): Flow<Boolean>
}

/**
 * The phone's Junction Warnings switch as the watch keeps it ([KeptPhoneSwitch]): off until the phone
 * says it is on.
 */
@Singleton
class PhoneJunctionWarningsSwitch internal constructor(
    onMarker: File,
    ioDispatcher: CoroutineDispatcher,
    scope: CoroutineScope
) : KeptPhoneSwitch(onMarker, isOnUnlessTold = false, ioDispatcher, scope),
    WatchJunctionWarningsSwitch {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        @ApplicationScope scope: CoroutineScope
    ) : this(File(context.noBackupFilesDir, ON_MARKER), ioDispatcher, scope)

    override fun isOn(): Flow<Boolean> = super.isOn()

    override fun readFrom(settings: WatchPhoneSettings): Boolean? = settings.junctionWarningsEnabled

    private companion object {
        const val ON_MARKER = "junction-warnings-on"
    }
}
