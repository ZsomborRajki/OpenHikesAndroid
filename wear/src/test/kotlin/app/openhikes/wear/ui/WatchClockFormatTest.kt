package app.openhikes.wear.ui

import android.app.Application
import android.content.Intent
import android.content.res.Configuration
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.wear.compose.material3.AppScaffold
import app.openhikes.core.common.watch.WaitingWalks
import app.openhikes.core.model.DistanceUnit
import app.openhikes.wear.record.WatchRecordingState
import com.google.common.truth.Truth.assertThat
import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w227dp-h227dp-round-watch")
class WatchClockFormatTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val originalTime1224 = Settings.System.getString(context.contentResolver, Settings.System.TIME_12_24)

    @After
    fun restoreClockSetting() {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, originalTime1224)
    }

    @Test
    fun interruptedRecordingTimeHonorsWatchClockSettingAndRefreshesOnReturn() {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "12")
        val stoppedAt = ZonedDateTime.of(2026, 6, 15, 15, 5, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        val now = stoppedAt + 600_000L
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.RESUMED)
        val noOpActions = WatchRecordingActions(
            onStart = {},
            onPause = {},
            onResume = {},
            onStop = {},
            onContinue = {},
            onSaveInterrupted = {},
            onRetrySave = {},
            onRetryRead = {},
            onDiscard = {},
            onAcknowledge = {},
            onRetryRejected = {},
            onDiscardRejected = { _, _ -> }
        )

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                OpenHikesWatchTheme(useDynamicColor = false) {
                    AppScaffold {
                        WatchRecordingScreen(
                            state = WatchRecordingState.Interrupted(
                                distanceMeters = 2_414.0,
                                stoppedAtEpochMillis = stoppedAt
                            ),
                            distanceUnit = DistanceUnit.METRIC,
                            waiting = WaitingWalks(isLoaded = true),
                            needsPermission = false,
                            actions = noOpActions,
                            nowEpochMillis = { now },
                            zone = ZoneOffset.UTC
                        )
                    }
                }
            }
        }

        composeRule.onNode(hasScrollToNodeAction())
            .performScrollToNode(hasText("Recording stopped at 3:05", substring = true))
        composeRule.onNodeWithText("Recording stopped at 15:05", substring = true).assertDoesNotExist()

        composeRule.runOnIdle {
            lifecycleOwner.setState(Lifecycle.State.CREATED)
            Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
            lifecycleOwner.setState(Lifecycle.State.RESUMED)
        }
        composeRule.waitForIdle()

        composeRule.onNode(hasScrollToNodeAction())
            .performScrollToNode(hasText("Recording stopped at 15:05", substring = true))
        composeRule.onNodeWithText("Recording stopped at 3:05", substring = true).assertDoesNotExist()
    }

    @Test
    fun theObservedClockFollowsTheSettingAfterAnInPlaceConfigurationChange() {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "12")
        val configuration = mutableStateOf(Configuration(context.resources.configuration))
        var observed: Boolean? = null
        composeRule.setContent {
            CompositionLocalProvider(LocalConfiguration provides configuration.value) {
                observed = rememberWatchIs24HourClock()
            }
        }
        composeRule.runOnIdle { assertThat(observed).isFalse() }

        // The screen stays, with the same context and lifecycle, and only its configuration changes.
        composeRule.runOnIdle {
            configuration.value = Configuration(configuration.value).apply { fontScale = 1.5f }
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
            context.sendBroadcast(Intent(Intent.ACTION_TIME_CHANGED))
        }
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.waitForIdle()

        composeRule.runOnIdle { assertThat(observed).isTrue() }
    }

    private class TestLifecycleOwner(initialState: Lifecycle.State) : LifecycleOwner {
        private val registry = LifecycleRegistry(this).apply { currentState = initialState }

        override val lifecycle: Lifecycle
            get() = registry

        fun setState(state: Lifecycle.State) {
            registry.currentState = state
        }
    }
}
