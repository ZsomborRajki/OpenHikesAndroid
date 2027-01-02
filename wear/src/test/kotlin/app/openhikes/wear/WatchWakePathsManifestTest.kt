package app.openhikes.wear

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.common.watch.WatchLinkPaths
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * A walk stopped on the watch reaches the phone without the hiker opening the watch's app again:
 * the phone's ask for walks, its answers, and the phone coming back in reach each wake the watch's
 * app through Play services' listener service, declared in the manifest, while its process is not
 * running. The service hands them to [app.openhikes.core.common.watch.WatchWalkSender].
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class WatchWakePathsManifestTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun thePhonesMessagesAboutWalksWakeTheWatchsApp() {
        listOf(WatchLinkPaths.WALK_REQUEST, WatchLinkPaths.WALK_ANSWER).forEach { path ->
            assertWithMessage(path).that(listenersFor(MESSAGE_RECEIVED, path)).containsExactly(LISTENER)
        }
    }

    /** The phone draws a trail's map after the hiker has looked away: each picture finds the app closed. */
    @Test
    fun aTrailAndThePicturesOfItsMapWakeTheWatchsApp() {
        listOf(WatchLinkPaths.TRAIL, WatchLinkPaths.TRAIL_MAP_PICTURE).forEach { path ->
            assertWithMessage(path).that(listenersFor(MESSAGE_RECEIVED, path)).containsExactly(LISTENER)
        }
    }

    /** A trail corrected or deleted on the phone does not wait for the watch's app to be opened. */
    @Test
    fun thePhonesAskForATrailCheckWakesTheWatchsApp() {
        val path = WatchLinkPaths.TRAIL_CHECK_REQUEST
        assertWithMessage(path).that(listenersFor(MESSAGE_RECEIVED, path)).containsExactly(LISTENER)
    }

    @Test
    fun thePhoneComingBackInReachWakesTheWatchsApp() {
        assertWithMessage(WatchLinkPaths.PHONE_CAPABILITY)
            .that(listenersFor(CAPABILITY_CHANGED, "/${WatchLinkPaths.PHONE_CAPABILITY}"))
            .containsExactly(LISTENER)
    }

    private fun listenersFor(action: String, path: String): List<String> {
        val intent = Intent(action)
            .setPackage(context.packageName)
            .setData(Uri.parse("wear://phone-node$path"))
        return context.packageManager.queryIntentServices(intent, 0)
            .filter { it.serviceInfo.exported }
            .map { it.serviceInfo.name }
    }

    private companion object {
        const val MESSAGE_RECEIVED = "com.google.android.gms.wearable.MESSAGE_RECEIVED"
        const val CAPABILITY_CHANGED = "com.google.android.gms.wearable.CAPABILITY_CHANGED"
        const val LISTENER = "app.openhikes.core.wearable.DataLayerListenerService"
    }
}
