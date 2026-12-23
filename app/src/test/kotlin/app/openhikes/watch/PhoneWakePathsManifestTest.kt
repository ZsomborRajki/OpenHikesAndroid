package app.openhikes.watch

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

/** Which of the watch's messages wake the phone's app: those it answers with no screen open. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class PhoneWakePathsManifestTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun aWalkAndAnAskForMapPicturesWakeTheAppAndNothingElseDoes() {
        val waking = listOf(WatchLinkPaths.WALK_OFFER, WatchLinkPaths.WALK_CHUNK, WatchLinkPaths.TRAIL_MAP_REQUEST)
        val others = listOf(WatchLinkPaths.TRAIL_CHECK, WatchLinkPaths.TRAIL_RECEIVED, WatchLinkPaths.TRAIL_MAP_PICTURE)

        waking.forEach { assertWithMessage(it).that(listenersFor(it)).containsExactly(LISTENER) }
        others.forEach { assertWithMessage(it).that(listenersFor(it)).isEmpty() }
    }

    private fun listenersFor(path: String): List<String> {
        val intent = Intent("com.google.android.gms.wearable.MESSAGE_RECEIVED")
            .setPackage(context.packageName)
            .setData(Uri.parse("wear://watch-node$path"))
        return context.packageManager.queryIntentServices(intent, 0).map { it.serviceInfo.name }
    }

    private companion object {
        const val LISTENER = "app.openhikes.core.wearable.DataLayerListenerService"
    }
}
