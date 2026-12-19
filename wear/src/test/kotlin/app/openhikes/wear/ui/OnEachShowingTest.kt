package app.openhikes.wear.ui

import android.app.Application
import android.os.Bundle
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.mutableIntStateOf
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/**
 * The home screen's showings, as the watch's activity goes through them: each one asks once, and a
 * recomposition or a recreation for a configuration change is not a showing.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w227dp-h227dp-round-watch")
class OnEachShowingTest {
    private var controller: ActivityController<ShowingActivity>? = null

    @After
    fun tearDown() {
        controller?.pause()?.stop()?.destroy()
        showings = 0
        tick.intValue = 0
    }

    @Test
    fun comingOnScreenIsOneShowingAndARecompositionIsNone() {
        controller = Robolectric.buildActivity(ShowingActivity::class.java).setup()
        idle()
        assertThat(showings).isEqualTo(1)

        repeat(3) {
            tick.intValue += 1
            idle()
        }

        assertThat(showings).isEqualTo(1)
    }

    @Test
    fun leavingTheScreenAndComingBackIsAnotherShowing() {
        val controller = Robolectric.buildActivity(ShowingActivity::class.java).setup().also { controller = it }
        idle()

        controller.pause().stop()
        idle()
        assertThat(showings).isEqualTo(1)
        controller.restart().start().resume()
        idle()

        assertThat(showings).isEqualTo(2)
    }

    @Test
    fun aRecreationForAConfigurationChangeIsTheSameShowing() {
        val first = Robolectric.buildActivity(ShowingActivity::class.java).setup().also { controller = it }
        idle()

        controller = first.recreate()
        idle()

        assertThat(showings).isEqualTo(1)

        // The recreated screen still counts its next showing.
        val recreated = checkNotNull(controller)
        recreated.pause().stop()
        recreated.restart().start().resume()
        idle()
        assertThat(showings).isEqualTo(2)
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** A screen that counts its showings, and recomposes whenever [tick] moves. */
    class ShowingActivity : ComponentActivity() {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            setContent {
                OnEachShowing { showings += 1 }
                BasicText("${tick.intValue}")
            }
        }
    }

    private companion object {
        var showings = 0
        val tick = mutableIntStateOf(0)
    }
}
