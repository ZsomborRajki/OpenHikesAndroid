package app.openhikes.billing

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import org.junit.Test

/**
 * The debug build's launch-only Pro grant can never reach a release build: the release build
 * compiles `src/main` and `src/release` (and a release-like build type its own set), so no source
 * set but the debug build's and the tests' may name the grant, and the release billing module
 * binds Google Play alone. Unit tests run against the debug build only, so this reads the release
 * sources themselves.
 */
class ReleaseProGrantContractTest {
    private val app = File(repositoryRoot(), "app")

    @Test
    fun releaseBindsGooglePlayAlone() {
        val module = File(app, "src/release/kotlin/app/openhikes/di/BillingModule.kt").readText()

        assertThat(module).contains("bindSubscriptionStore(impl: PlayBillingSubscriptionStore)")
        assertThat(module).doesNotContain("LaunchGranted")
    }

    @Test
    fun nothingTheReleaseBuildCompilesNamesTheGrant() {
        // Every source set but the debug build's and the tests': main, release, and any later
        // release-like set (a benchmark or staging build type) without needing this list updated.
        val sourceSets = File(app, "src").listFiles().orEmpty().filter { it.isDirectory && !it.isDebugOrTestOnly() }
        assertThat(sourceSets.map { it.name }).containsAtLeast("main", "release")
        val releaseSources = sourceSets.flatMap { dir ->
            dir.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java", "xml") }.toList()
        }
        assertThat(releaseSources).isNotEmpty()
        for (file in releaseSources) {
            val text = file.readText()
            for (name in GRANT_NAMES) {
                assertWithMessage("${file.relativeTo(app)} names $name").that(text).doesNotContain(name)
            }
        }
    }

    @Test
    fun theReleaseLaunchParserReadsNoLaunchFlags() {
        val reader = File(app, "src/release/kotlin/app/openhikes/launch/LaunchConfigReader.kt").readText()

        assertThat(reader).contains("LaunchConfig.Production")
        assertThat(reader).doesNotContain("extras")
    }

    private companion object {
        val GRANT_NAMES =
            listOf("LaunchGrantedSubscriptionStore", "grantsPro", "ui_test_grants_pro", "EXTRA_GRANTS_PRO")

        /** The debug build's own sources and the test suites, which no release-like build compiles. */
        fun File.isDebugOrTestOnly(): Boolean =
            name == "debug" || name == "test" || name == "androidTest" || name.startsWith("screenshotTest")

        fun repositoryRoot(): File =
            generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
                .first { File(it, "settings.gradle.kts").isFile }
    }
}
