package app.openhikes

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The limits JavaCPP works with in the app's own process, before any activity has run in it.
 *
 * Android creates the content providers of the app's merged manifest before it starts the test, and
 * one of them turns off the limit on the process. The test opens no activity, so code that ran only
 * with one could not pass it, and the Test Orchestrator gives it a process no other test has used.
 * Only a device shows this: Robolectric does not create a manifest's content providers at startup.
 */
class MapMemoryLimitInstrumentedTest {
    @Test
    fun theProcessStartsWithoutTheMapLibrarysLimitOnItsMemory() {
        assertThat(javaCppLimit("maxPhysicalBytes")).isEqualTo(0L)
        assertThat(javaCppLimit("maxBytes")).isEqualTo(Runtime.getRuntime().maxMemory())
    }

    /** A limit as JavaCPP reports it. The app does not compile against JavaCPP, only MapLibre does. */
    private fun javaCppLimit(name: String): Long =
        Class.forName("org.bytedeco.javacpp.Pointer").getMethod(name).invoke(null) as Long
}
