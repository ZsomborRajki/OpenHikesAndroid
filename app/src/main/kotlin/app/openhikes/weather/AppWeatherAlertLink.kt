package app.openhikes.weather

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import app.openhikes.core.data.WeatherAlertAppLink
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.WeatherAlertSeverity
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** Leads a severe-weather notification into the app through the non-exported [WeatherWarningActivity]. */
internal class AppWeatherAlertLink @Inject constructor(@ApplicationContext private val context: Context) :
    WeatherAlertAppLink {
    override val smallIcon: Int = OpenHikesIcons.Hiking

    /**
     * The warning's id is the intent's identifier as well as an extra, so `FLAG_UPDATE_CURRENT`
     * never rewrites the warning an earlier notification still leads to.
     */
    override fun openIntent(warning: OpenedWeatherWarning): PendingIntent = PendingIntent.getActivity(
        context,
        REQUEST_CODE_OPEN,
        Intent(context, WeatherWarningActivity::class.java)
            .setIdentifier(warning.id)
            .putExtra(EXTRA_WARNING_ID, warning.id)
            .putExtra(EXTRA_WARNING_SEVERITY, warning.severity.storageKey),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
}

/** The warning an intent of [AppWeatherAlertLink] carries, or `null` when it names none. */
internal fun Intent.openedWeatherWarning(): OpenedWeatherWarning? {
    val id = getStringExtra(EXTRA_WARNING_ID)?.takeIf { it.isNotBlank() }
    val severity = getStringExtra(EXTRA_WARNING_SEVERITY)?.let(WeatherAlertSeverity::fromStorageKey)
    return if (id == null || severity == null) null else OpenedWeatherWarning(id, severity)
}

private const val REQUEST_CODE_OPEN = 4202
private const val EXTRA_WARNING_ID = "app.openhikes.weather.extra.WARNING_ID"
private const val EXTRA_WARNING_SEVERITY = "app.openhikes.weather.extra.WARNING_SEVERITY"
