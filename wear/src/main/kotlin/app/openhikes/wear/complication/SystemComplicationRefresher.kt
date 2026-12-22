package app.openhikes.wear.complication

import android.content.ComponentName
import android.content.Context
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * Asks the system to fetch [HikeComplicationService]'s data again.
 */
class SystemComplicationRefresher @Inject constructor(@ApplicationContext private val context: Context) :
    ComplicationRefresher {
    override fun requestUpdate() {
        ComplicationDataSourceUpdateRequester
            .create(context, ComponentName(context, HikeComplicationService::class.java))
            .requestUpdateAll()
    }
}
