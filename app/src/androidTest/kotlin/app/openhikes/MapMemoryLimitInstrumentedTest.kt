package app.openhikes

import androidx.test.core.app.ActivityScenario
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Rule
import org.junit.Test

/**
 * The limits JavaCPP works with once the app is open, from the app's own merged manifest and in a
 * process Android started. Only a device shows this: Robolectric does not create a manifest's
 * content providers at startup, and it is one of them that turns off the limit on the process.
 */
@HiltAndroidTest
class MapMemoryLimitInstrumentedTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Test
    fun theOpenAppHasNoMapLibraryLimitOnTheMemoryOfTheWholeProcess() {
        ActivityScenario.launch(MainActivity::class.java).use {
            assertThat(javaCppLimit("maxPhysicalBytes")).isEqualTo(0L)
            assertThat(javaCppLimit("maxBytes")).isEqualTo(Runtime.getRuntime().maxMemory())
        }
    }

    /** A limit as JavaCPP reports it. The app does not compile against JavaCPP, only MapLibre does. */
    private fun javaCppLimit(name: String): Long =
        Class.forName("org.bytedeco.javacpp.Pointer").getMethod(name).invoke(null) as Long
}
