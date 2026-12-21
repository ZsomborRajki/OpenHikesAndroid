package app.openhikes.wear.ui

import android.Manifest
import android.app.Application
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The hiker's answer to the app's request to post notifications reaches what waited for it. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w227dp-h227dp-round-watch")
class NotificationPermissionRequestTest {
    @get:Rule
    val compose = createComposeRule()

    private val asked = mutableListOf<Any?>()
    private var answer: () -> Unit = {}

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
                answer = { dispatchResult(requestCode, true) }
            }
        }
    }

    @Test
    fun theAnswerIsPassedOnOnceItIsGiven() {
        var answers = 0
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides system) {
                NotificationPermissionRequest(onAnswered = { answers += 1 })
            }
        }
        compose.waitForIdle()
        assertThat(asked).containsExactly(Manifest.permission.POST_NOTIFICATIONS)
        assertThat(answers).isEqualTo(0)

        compose.runOnIdle { answer() }

        assertThat(answers).isEqualTo(1)
    }
}
