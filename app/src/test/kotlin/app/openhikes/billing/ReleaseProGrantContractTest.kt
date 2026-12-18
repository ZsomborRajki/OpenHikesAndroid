package app.openhikes.billing

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import org.junit.Test

/**
 * The debug build's launch-only Pro grant can never reach a release build: the release build
 * compiles `src/main` and `src/release` (and the release-like benchmark build the same), so
 * neither may name the grant, and the release billing module binds Google Play alone. Unit tests
 * run against the debug build only, so this reads the release sources themselves.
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
        val releaseSources = listOf("src/main", "src/release").flatMap { dir ->
            File(app, dir).walkTopDown().filter { it.isFile && it.extension in setOf("kt", "xml") }.toList()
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

        fun repositoryRoot(): File =
            generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
                .first { File(it, "settings.gradle.kts").isFile }
    }
}
