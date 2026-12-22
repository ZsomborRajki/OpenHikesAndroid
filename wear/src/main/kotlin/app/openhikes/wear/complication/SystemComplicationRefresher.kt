package app.openhikes.wear.complication

import android.content.ComponentName
import android.content.Context
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * Asks the system to fetch [HikeComplicationService]'s data again, with a broadcast.
 *
 * That is why the library stays at 1.2.1. From 1.3.0 on it calls the Wear SDK instead on Android 16,
 * in a coroutine of its own that nothing can catch from outside: a call the system fails would close
 * the app, and with it a hike being recorded. It also sends its answers from several threads, so an
 * old one could arrive last; after a broadcast they go out in order, from the main thread.
 */
class SystemComplicationRefresher @Inject constructor(@ApplicationContext private val context: Context) :
    ComplicationRefresher {
    override fun requestUpdate() {
        ComplicationDataSourceUpdateRequester
            .create(context, ComponentName(context, HikeComplicationService::class.java))
            .requestUpdateAll()
    }
}
