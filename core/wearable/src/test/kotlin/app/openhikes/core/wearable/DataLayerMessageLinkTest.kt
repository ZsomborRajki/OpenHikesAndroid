package app.openhikes.core.wearable

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.common.watch.WatchLinkPaths
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * A device without Play services (here, Robolectric's) has no watch: the link answers with no
 * peers, sends nothing, and delivers no messages, without ever reaching for a Google API.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class DataLayerMessageLinkTest {
    private val link = DataLayerMessageLink(ApplicationProvider.getApplicationContext())

    @Test
    fun withoutPlayServicesThereAreNoPeersAndNothingIsSent() = runTest {
        assertThat(link.nearbyPeers(WatchLinkPaths.WATCH_CAPABILITY)).isEmpty()
        assertThat(link.send("node", WatchLinkPaths.RECORDING, byteArrayOf(1))).isFalse()
        assertThat(link.messages.toList()).isEmpty()
    }
}
