package app.openhikes.wear.ui

import android.Manifest
import android.app.Application
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The hiker's answer to the app's request to post notifications reaches what waited for it. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w227dp-h227dp-round-watch")
class NotificationPermissionRequestTest {
    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val folder = TemporaryFolder()

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun TestScope.refusal() = WatchNotificationRefusal(
        marker = { File(folder.root, "refused") },
        ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        scope = backgroundScope
    )

    private val asked = mutableListOf<Any?>()
    private var answer: (Boolean) -> Unit = {}

    /** The system's request, which stays up until [answer]. */
    private val system = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?
            ) {
                asked += input
                answer = { dispatchResult(requestCode, it) }
            }
        }
    }

    @Test
    fun theAnswerIsPassedOnOnceItIsGiven() = runTest {
        val refusal = refusal()
        var answers = 0
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides system) {
                NotificationPermissionRequest(refusal, onAnswered = { answers += 1 })
            }
        }
        compose.waitForIdle()
        assertThat(asked).containsExactly(Manifest.permission.POST_NOTIFICATIONS)
        assertThat(answers).isEqualTo(0)

        compose.runOnIdle { answer(true) }

        assertThat(answers).isEqualTo(1)
    }

    @Test
    fun aRefusalIsRememberedWhenTheAppOpensAgain() = runTest {
        val launches = listOf(refusal(), refusal())
        val index = mutableIntStateOf(0)
        var answers = 0
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides system) {
                key(index.intValue) {
                    NotificationPermissionRequest(launches[index.intValue], onAnswered = { answers += 1 })
                }
            }
        }
        compose.runOnIdle { answer(false) }
        compose.runOnIdle { index.intValue = 1 }
        compose.waitForIdle()

        assertThat(answers).isEqualTo(1)
        assertThat(asked).containsExactly(Manifest.permission.POST_NOTIFICATIONS)
    }
}
