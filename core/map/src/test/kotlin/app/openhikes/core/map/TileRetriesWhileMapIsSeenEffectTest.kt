package app.openhikes.core.map

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.awaitCancellation
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** When the live map may ask for its failed tiles again: only while the hiker can see it. */
@RunWith(RobolectricTestRunner::class)
class TileRetriesWhileMapIsSeenEffectTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val retries = LiveMapTileRetries(TestClock())
    private var isCovered by mutableStateOf(false)
    private var isAsking = false
    private var compositions = 0
    private val app = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this)
    }

    @Before
    fun setUp() {
        app.lifecycle.currentState = Lifecycle.State.RESUMED
        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides app) {
                TileRetriesWhileMapIsSeenEffect(retries, isMapCovered = { isCovered })
                SideEffect { compositions++ }
            }
            LaunchedEffect(Unit) {
                retries.whileInSight {
                    isAsking = true
                    try {
                        awaitCancellation()
                    } finally {
                        isAsking = false
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun aScreenOverTheWholeMapStopsItUntilItCloses() {
        assertThat(isAsking).isTrue()
        val before = compositions

        isCovered = true
        composeRule.waitForIdle()
        assertThat(isAsking).isFalse()

        isCovered = false
        composeRule.waitForIdle()
        assertThat(isAsking).isTrue()
        assertThat(compositions).isEqualTo(before)
    }

    @Test
    fun theAppInTheBackgroundStopsItAndACoveredMapStaysStoppedOnReturn() {
        moveTo(Lifecycle.State.CREATED)
        assertThat(isAsking).isFalse()

        isCovered = true
        moveTo(Lifecycle.State.RESUMED)
        assertThat(isAsking).isFalse()

        isCovered = false
        composeRule.waitForIdle()
        assertThat(isAsking).isTrue()
    }

    private fun moveTo(state: Lifecycle.State) {
        composeRule.runOnIdle { app.lifecycle.currentState = state }
        composeRule.waitForIdle()
    }
}
