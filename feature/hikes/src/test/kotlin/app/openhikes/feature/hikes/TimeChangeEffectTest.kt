package app.openhikes.feature.hikes

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TimeChangeEffectTest {
    @get:Rule
    val composeRule = createComposeRule()

    private class ScreenLifecycle : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @Test
    fun hearsTheMinuteAndClockChangesOnlyWhileStarted() {
        val screen = ScreenLifecycle().apply { registry.currentState = Lifecycle.State.RESUMED }
        var calls = 0
        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides screen) {
                TimeChangeEffect(onTimeChanged = { calls += 1 })
            }
        }
        composeRule.waitForIdle()
        // Started: asked once for any moment that passed while stopped.
        assertThat(calls).isEqualTo(1)

        broadcast(Intent.ACTION_TIME_TICK)
        broadcast(Intent.ACTION_TIMEZONE_CHANGED)
        assertThat(calls).isEqualTo(3)

        composeRule.runOnIdle { screen.registry.currentState = Lifecycle.State.CREATED }
        broadcast(Intent.ACTION_TIME_TICK)
        assertThat(calls).isEqualTo(3)
    }

    private fun broadcast(action: String) {
        ApplicationProvider.getApplicationContext<Context>().sendBroadcast(Intent(action))
        composeRule.waitForIdle()
    }
}
