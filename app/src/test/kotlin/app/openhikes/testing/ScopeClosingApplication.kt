package app.openhikes.testing

import android.app.Application
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import org.robolectric.Shadows.shadowOf

/**
 * Base of [JourneyApplication], the Hilt application every Robolectric journey runs on. It ends
 * the test's application coroutine scope in [onTerminate], which Robolectric calls when a test
 * ends and before it resets the Android environment. A phone never calls [onTerminate]: there the
 * scope lasts as long as the process.
 */
open class ScopeClosingApplication : Application() {
    private val closer = ApplicationScopeCloser { shadowOf(Looper.getMainLooper()).idle() }

    /** Ends [scope] when this test ends. Called by `TestApplicationScopeModule`. */
    fun closeOnTerminate(scope: CoroutineScope) = closer.track(scope)

    override fun onTerminate() {
        closer.close()
        super.onTerminate()
    }
}
