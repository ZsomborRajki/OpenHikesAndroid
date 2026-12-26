package app.openhikes.feature.settings

import android.app.Activity
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.testing.android.FakeDriveSync
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DriveConsentTest {
    @get:Rule
    val compose = createComposeRule()

    private val drive = FakeDriveSync()
    private val registry = ConsentRegistry()

    @Test
    fun consumesOneRequestAndPassesOnlyASuccessfulResultToTheProvider() {
        show()
        assertThat(registry.requests).isEmpty()
        val request = prompt()
        drive.consent.value = request
        compose.waitForIdle()
        assertThat(registry.requests.single().intentSender).isEqualTo(request.intentSender)
        assertThat(drive.consent.value).isNull()
        val reply = Intent("access")
        compose.runOnUiThread { registry.answer(Activity.RESULT_OK, reply) }
        assertThat(drive.replies).containsExactly(reply)
        drive.consent.value = request
        compose.waitForIdle()
        compose.runOnUiThread { registry.answer(Activity.RESULT_CANCELED, Intent("discard")) }
        assertThat(drive.replies).containsExactly(reply, null).inOrder()
        assertThat(registry.requests).hasSize(2)
    }

    @Test
    fun unavailablePickerEndsTheRequestAndDoesNotLaunchAgain() {
        registry.unavailable = true
        show()
        drive.consent.value = prompt()
        compose.waitForIdle()
        assertThat(drive.consent.value).isNull()
        assertThat(drive.replies).containsExactly(null)
        assertThat(registry.requests).hasSize(1)
    }

    private fun prompt(): PendingIntent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val intent = Intent("choose").setPackage(context.packageName)
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
    }

    private fun show() {
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registry) {
                DriveConsent(drive)
            }
        }
        compose.waitForIdle()
    }

    private class ConsentRegistry :
        ActivityResultRegistry(),
        ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry = this
        private var code = 0
        val requests = mutableListOf<IntentSenderRequest>()
        var unavailable = false

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?
        ) {
            requests.add(input as IntentSenderRequest)
            if (unavailable) throw ActivityNotFoundException()
            code = requestCode
        }

        fun answer(result: Int, data: Intent) = dispatchResult(code, result, data)
    }
}
