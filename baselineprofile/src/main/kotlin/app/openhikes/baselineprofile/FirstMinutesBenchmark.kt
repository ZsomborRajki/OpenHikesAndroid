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
 * Measured at 2a264954f on an API 36 Pixel 8 emulator (arm64, software rendering). Each round
 * installed each build afresh and ran five iterations per test. The first build alternated by round.
 * Figures are medians in ms (5th to 95th percentiles), libraries alone then with the app profile.
 *
 * Four pairs after our builds finished, 20 launches and 953 / 977 first-drag frames per build:
 * - Cold start to initial display: 462.1 (315.6 to 1282.9) vs 428.1 (338.0 to 502.0).
 * - Frame CPU time: 17.0 (8.2 to 23.5) vs 17.2 (8.3 to 20.0).
 * - Frame overrun: 1.0 (-2.4 to 9.4) vs 1.1 (-2.2 to 4.7).
 *
 * Startup improved in three pairs, with a median paired gain of 28.2 ms. Host load ranged from
 * 6 to 13 until the last library-only run, when it rose to 67. Excluding that entire pair leaves
 * startup medians of 448.7 and 426.0 ms. Neither frame metric improved consistently.
 *
 * An earlier ten pairs alongside Gradle builds (load 20 to 45) gave the opposite signal over
 * 50 launches and 1880 / 1871 frames per build:
 * - Cold start: 768.4 (411.0 to 1703.8) vs 915.9 (467.1 to 1762.6), faster in three pairs.
 * - Frame CPU time: 57.7 (12.2 to 172.8) vs 52.9 (14.1 to 172.9).
 * - Frame overrun: 67.8 (1.2 to 221.0) vs 57.6 (1.3 to 235.6).
 *
 * The emulator shares the host's CPUs. The smaller startup time under lighter load is tentative.
 * Measure again on a phone before drawing conclusions about what hikers experience.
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
