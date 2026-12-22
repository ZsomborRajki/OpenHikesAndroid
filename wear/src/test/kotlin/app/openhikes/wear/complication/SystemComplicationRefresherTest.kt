package app.openhikes.wear.complication

import android.app.Application
import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.core.content.IntentCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class SystemComplicationRefresherTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    /** Version 1.3.0 of the library calls the Wear SDK on Android 16, where a failure closes the app. */
    @Test
    @Config(sdk = [35, 36])
    fun aWatchIsAskedWithABroadcastOnEveryVersionOfWearOs() {
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_WATCH, true)

        SystemComplicationRefresher(context).requestUpdate()

        val request = shadowOf(context).broadcastIntents.single()
        assertThat(request.action).isEqualTo("android.support.wearable.complications.ACTION_REQUEST_UPDATE_ALL")
        assertThat(request.`package`).isEqualTo("com.google.android.wearable.app")
        assertThat(
            IntentCompat.getParcelableExtra(
                request,
                "android.support.wearable.complications.EXTRA_PROVIDER_COMPONENT",
                ComponentName::class.java
            )
        ).isEqualTo(ComponentName(context, HikeComplicationService::class.java))
    }
}
