package app.openhikes.watch

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.R
import app.openhikes.core.common.watch.WatchLinkPaths
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class PhoneCapabilityResourceTest {
    @Test
    fun thePhoneDeclaresTheCapabilityTheWatchLooksFor() {
        val declared = ApplicationProvider.getApplicationContext<Application>()
            .resources
            .getStringArray(R.array.android_wear_capabilities)

        assertThat(declared.toList()).containsExactly(WatchLinkPaths.PHONE_CAPABILITY)
    }
}
