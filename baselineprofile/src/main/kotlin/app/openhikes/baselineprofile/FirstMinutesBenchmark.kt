package app.openhikes.baselineprofile

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.baselineprofile.WalkWithNoSignal.Companion.APP_PACKAGE
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Times what the Baseline Profile is for, a tester's first minutes on a new install: a cold start, and
 * the first drag of the home sheet in a new process.
 *
 * The app is compiled as an install from Google Play compiles it, from the profile its APK carries
 * ([BaselineProfileMode.Require]). `baselineprofile/compare.py` runs both tests by turns against two
 * builds of `benchmarkRelease`: one with every rule, and one with only those the libraries bring
 * (Compose and the rest), which is what a build without this module's profile would ship.
 *
 * Not measured yet, so what the profile gains is unknown. `compare.py` prints the medians and spread of
 * both builds; keep them here, with the device and the computer's load they were taken on.
 */
@RunWith(AndroidJUnit4::class)
class FirstMinutesBenchmark {
    @get:Rule(order = 0)
    val walk = WalkWithNoSignal()

    @get:Rule(order = 1)
    val benchmark = MacrobenchmarkRule()

    @Test
    fun coldStart() {
        benchmark.measureRepeated(
            packageName = APP_PACKAGE,
            metrics = listOf(StartupTimingMetric()),
            compilationMode = AS_INSTALLED,
            startupMode = StartupMode.COLD,
            iterations = ITERATIONS,
            setupBlock = { pressHome() }
        ) {
            startActivityAndWait()
        }
    }

    @Test
    fun firstSheetDrag() {
        benchmark.measureRepeated(
            packageName = APP_PACKAGE,
            metrics = listOf(FrameTimingMetric()),
            compilationMode = AS_INSTALLED,
            iterations = ITERATIONS,
            setupBlock = {
                killProcess()
                pressHome()
                startActivityAndWait()
                walk.app.awaitMap()
            }
        ) {
            walk.app.dragSheetUp()
        }
    }

    private companion object {
        val AS_INSTALLED = CompilationMode.Partial(BaselineProfileMode.Require)

        // Few, as compare.py alternates the two builds over many short rounds.
        const val ITERATIONS = 5
    }
}
