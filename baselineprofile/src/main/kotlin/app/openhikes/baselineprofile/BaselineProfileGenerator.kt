package app.openhikes.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.baselineprofile.WalkWithNoSignal.Companion.APP_PACKAGE
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Records the app's Baseline Profile, the list of classes and methods Android compiles when it
 * installs the app, by walking through a tester's first minutes: the launch, the home sheet, the start
 * of a recording, My Hikes, and a hike's details.
 *
 * `./gradlew :app:generateReleaseBaselineProfile` runs it on the managed phone and writes
 * `app/src/release/generated/baselineProfiles/`, which is checked in and which every release build
 * reads; no build runs this by itself. It drives `nonMinifiedRelease`, `release` without R8, so the
 * profile holds the names in the source, and R8 rewrites them to its own when it minifies `release`.
 * `BaselineProfileTest` (`:app`) fails once too many of its classes are gone from the app.
 *
 * What the launch runs is written as the Startup Profile too (`startup-prof.txt`), which R8 lays out
 * together at the front of the app's code.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule(order = 0)
    val walk = WalkWithNoSignal()

    @get:Rule(order = 1)
    val baselineProfile = BaselineProfileRule()

    @Test
    fun launch() {
        baselineProfile.collect(
            packageName = APP_PACKAGE,
            maxIterations = MAX_ITERATIONS,
            includeInStartupProfile = true
        ) {
            launchToMap()
        }
    }

    @Test
    fun firstHike() {
        val recorded = baselineProfile.collectWithResults(
            packageName = APP_PACKAGE,
            maxIterations = MAX_ITERATIONS
        ) {
            launchToMap()
            walk.app.dragSheetUp()
            walk.app.lowerSheet()
            walk.app.recordUntil(points = RECORDED_POINTS)
            walk.app.stopAndSave(HIKE_TITLE)
            walk.app.closeHikeDetails()
            walk.app.openHikeFromMyHikes(HIKE_TITLE)
            walk.app.closeHikeDetails()
        }
        recorded.baselineProfiles.map(::File).forEach(::markHot)
    }

    /**
     * Marks the methods that ran only after the launch (`P`) as hot too (`HP`). Android compiles a
     * method from a profile when it is hot or part of the launch, and records one as hot only once it
     * ran often, so without this the recording screen and the hike's details would stay interpreted.
     */
    private fun markHot(profile: File) {
        profile.writeText(profile.readText().replace(AFTER_LAUNCH_ONLY, "HP"))
    }

    private fun MacrobenchmarkScope.launchToMap() {
        pressHome()
        startActivityAndWait()
        walk.app.awaitMap()
    }

    private companion object {
        const val HIKE_TITLE = "Profiled walk"
        const val RECORDED_POINTS = 2

        // Each run adds what it ran to the profile. The map and GPS work on threads of their own, so
        // no two runs are quite alike and waiting for three equal ones would take all fifteen runs.
        const val MAX_ITERATIONS = 5

        // A rule is its flags (H, S, P), then the class and method: "PLapp/openhikes/…;->…".
        val AFTER_LAUNCH_ONLY = Regex("^P(?=L)", RegexOption.MULTILINE)
    }
}
