package app.openhikes.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.os.LocaleList
import androidx.glance.appwidget.GlanceAppWidgetManager
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Gives the Trail Stats widget its picture in the launcher's widget picker.
 *
 * The picture is generated: Glance draws [TrailStatsGlanceWidget.providePreview] (a placeholder
 * walk, never a hike from the library) and hands it to the launcher, which keeps it across
 * restarts. So it is in the hiker's language and units, and it needs no image checked in for every
 * language. A static picture would have to be one or the other.
 *
 * Android limits how often an app may publish one, so it is published only when the launcher has
 * none, and again when the language changes. A publish that is refused or fails leaves the
 * picker's last picture, or its plain icon, in place until the next configuration change tries
 * again: it is a picture, never worth a retry loop.
 */
@Singleton
class TrailStatsWidgetPreviews @Inject constructor(
    @ApplicationContext private val context: Context,
    @ApplicationScope private val applicationScope: CoroutineScope,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {
    @Volatile
    private var publishedLocales: LocaleList? = null

    /** At start: publishes the picture unless the launcher already holds one. */
    fun publishIfMissing() {
        publishedLocales = context.resources.configuration.locales
        applicationScope.launch(ioDispatcher) {
            val provider = provider() ?: return@launch
            if (provider.generatedPreviewCategories and AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN == 0) {
                publish()
            }
        }
    }

    /** After a configuration change: publishes the picture again if the language changed. */
    fun onConfigurationChanged() {
        val locales = context.resources.configuration.locales
        if (locales == publishedLocales) return
        publishedLocales = locales
        republish()
    }

    /** Publishes the picture again, as after a change of the system language. */
    fun republish() {
        applicationScope.launch(ioDispatcher) {
            if (provider() != null) publish()
        }
    }

    /** The launcher's record of the widget, or `null` where no launcher knows it. */
    private fun provider(): AppWidgetProviderInfo? = runCatching {
        AppWidgetManager.getInstance(context)
            .getInstalledProvidersForPackage(context.packageName, null)
            .firstOrNull { it.provider.className == TrailStatsWidgetReceiver::class.java.name }
    }.getOrNull()

    private suspend fun publish() {
        val accepted = try {
            GlanceAppWidgetManager(context).setWidgetPreviews(TrailStatsWidgetReceiver::class) ==
                GlanceAppWidgetManager.SET_WIDGET_PREVIEWS_RESULT_SUCCESS
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        // Not drawn this time: forget the language, so the next configuration change tries again.
        if (!accepted) publishedLocales = null
    }
}
