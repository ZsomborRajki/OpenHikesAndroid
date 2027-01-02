package app.openhikes.testing

import android.os.Handler
import android.os.Looper
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class)
class MainLooperWaitsTest {
    private val mainHandler = Handler(Looper.getMainLooper())

    @Test
    fun whatAnotherThreadPostsIsRun() {
        val handled = AtomicInteger()
        val poster = thread { mainHandler.post { handled.incrementAndGet() } }

        idleMainLooperUntil("the post to be handled") { handled.get() == 1 }

        poster.join()
        assertThat(handled.get()).isEqualTo(1)
    }

    @Test
    fun aWaitInVainFailsAndSaysWhatItWaitedFor() {
        val failure = assertThrows(AssertionError::class.java) {
            idleMainLooperUntil("the tile to change", timeoutMillis = 20L) { false }
        }

        assertThat(failure).hasMessageThat().contains("the tile to change")
    }

    @Test
    fun aConditionThatTheNextWorkUndoesDoesNotCount() {
        var looks = 0

        val failure = runCatching {
            idleMainLooperUntil("a lasting state", timeoutMillis = 20L) { looks++ == 0 }
        }.exceptionOrNull()

        assertThat(failure).isInstanceOf(AssertionError::class.java)
    }
}
