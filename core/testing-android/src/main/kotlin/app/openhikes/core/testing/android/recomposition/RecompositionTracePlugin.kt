package app.openhikes.core.testing.android.recomposition

import org.robolectric.pluginapi.TestEnvironmentLifecyclePlugin

/**
 * Starts the recomposition trace before each Robolectric test, in every module that has
 * `:core:testing-android` on its test classpath, without the test naming a rule or a runner.
 * Robolectric finds it through `META-INF/services` and calls it while setting a test up.
 *
 * Robolectric loads its plugins outside the sandbox and the app's classes, Compose included,
 * inside it, so a direct call from here would reach a second copy of the recorder whose tracer no
 * composable reports to. The thread's context class loader is the sandbox while a test is set up,
 * which is where the recorder is asked for.
 */
class RecompositionTracePlugin : TestEnvironmentLifecyclePlugin {
    override fun onSetupApplicationState() {
        if (System.getProperty(RecompositionTraceRecorder.DIRECTORY_PROPERTY).isNullOrEmpty()) return
        val sandbox = Thread.currentThread().contextClassLoader ?: return
        sandbox.loadClass(RECORDER).getMethod(BEGIN_TEST).invoke(null)
    }

    private companion object {
        const val RECORDER = "app.openhikes.core.testing.android.recomposition.RecompositionTraceRecorder"
        const val BEGIN_TEST = "beginTest"
    }
}
