package app.openhikes.releasetest

import android.app.Instrumentation
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.RemoteViews
import android.widget.TextView

/**
 * Places one of an app's Home Screen widgets the way a launcher does: this test process is the
 * widget host, binds a widget id to the app's provider, opens the provider's setup screen, and
 * keeps every [RemoteViews] update the app sends.
 *
 * A real launcher's drag-and-drop is a different app on every image; hosting the widget here runs
 * the same app code (the provider's update broadcast, the setup activity, the widget's redraw)
 * with nothing from the launcher in the way. Binding needs `appwidget grantbind` for this package.
 */
class HostedAppWidget private constructor(
    private val instrumentation: Instrumentation,
    private val host: AppWidgetHost,
    val provider: AppWidgetProviderInfo,
    val appWidgetId: Int
) : AutoCloseable {
    private lateinit var hostView: AppWidgetHostView

    /** Opens the provider's setup screen for this widget, as a launcher does on placing it. */
    fun startSetup(context: Context) {
        val setup = checkNotNull(provider.configure) { "The widget has no setup screen" }
        context.startActivity(
            Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)
                .setComponent(setup)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /** Every text and content description the widget shows now. */
    fun shownText(): List<String> {
        val found = mutableListOf<String>()
        instrumentation.runOnMainSync { collectText(hostView, found) }
        return found
    }

    override fun close() {
        instrumentation.runOnMainSync {
            host.stopListening()
            host.deleteHost()
        }
    }

    private fun collectText(view: View, into: MutableList<String>) {
        view.contentDescription?.toString()?.takeIf(String::isNotBlank)?.let(into::add)
        (view as? TextView)?.text?.toString()?.takeIf(String::isNotBlank)?.let(into::add)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) collectText(view.getChildAt(index), into)
        }
    }

    companion object {
        // Any number no other host on the device uses.
        private const val HOST_ID = 0x0E1

        /**
         * Binds a new widget of [packageName]'s provider [receiverClass] to a host in this process. A
         * manifest component keeps its class name through R8, so the name finds it in the minified
         * build too.
         */
        fun place(instrumentation: Instrumentation, packageName: String, receiverClass: String): HostedAppWidget {
            val context = instrumentation.targetContext
            val manager = AppWidgetManager.getInstance(context)
            val providers = manager.getInstalledProvidersForPackage(packageName, null)
            val provider = checkNotNull(providers.singleOrNull { it.provider.className == receiverClass }) {
                "$packageName has no widget provider $receiverClass; it has ${providers.map { it.provider.className }}"
            }
            lateinit var hosted: HostedAppWidget
            instrumentation.runOnMainSync {
                val host = AppWidgetHost(context, HOST_ID)
                host.startListening()
                val appWidgetId = host.allocateAppWidgetId()
                check(manager.bindAppWidgetIdIfAllowed(appWidgetId, provider.provider)) {
                    "This test package may not bind widgets; run appwidget grantbind first"
                }
                hosted = HostedAppWidget(instrumentation, host, provider, appWidgetId).also {
                    it.hostView = host.createView(context, appWidgetId, provider)
                }
            }
            return hosted
        }
    }
}
