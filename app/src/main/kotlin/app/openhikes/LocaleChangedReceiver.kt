package app.openhikes

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.openhikes.core.location.JunctionVoice
import app.openhikes.core.location.NotificationChannelLocalizer
import app.openhikes.widget.TrailStatsWidgetPreviews
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Renames OpenHikes's notification channels when the language changes while the app is not
 * running, so system settings list them in the hiker's language before anything posts again, and
 * draws the Trail Stats widget's picture in the widget picker again in it.
 */
@AndroidEntryPoint
class LocaleChangedReceiver : BroadcastReceiver() {
    @Inject
    lateinit var notificationChannelLocalizer: NotificationChannelLocalizer

    @Inject
    lateinit var junctionVoice: JunctionVoice

    @Inject
    lateinit var trailStatsWidgetPreviews: TrailStatsWidgetPreviews

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_LOCALE_CHANGED) {
            notificationChannelLocalizer.refreshExistingChannels()
            junctionVoice.onLocaleChanged()
            trailStatsWidgetPreviews.onConfigurationChanged()
        }
    }
}
