package app.openhikes.buildlogic

import com.google.common.truth.Truth.assertThat
import org.gradle.api.InvalidUserDataException
import org.junit.Assert.assertThrows
import org.junit.Test

class ReleaseVersionsTest {
    @Test
    fun `a tag names the version and the run number numbers both apps`() {
        val version = ReleaseVersions.resolve(tag = "v1.2.3", runNumber = "57")

        assertThat(version).isEqualTo(ReleaseVersion("1.2.3", phoneVersionCode = 57, watchVersionCode = 1_000_000_057))
        assertThat(version.versionCode(FormFactor.PHONE)).isEqualTo(57)
        assertThat(version.versionCode(FormFactor.WATCH)).isEqualTo(1_000_000_057)
    }

    @Test
    fun `a suffix after a hyphen stays in the name`() {
        assertThat(ReleaseVersions.resolve("v0.1.0-beta.1", "3").name).isEqualTo("0.1.0-beta.1")
        assertThat(ReleaseVersions.resolve("v2.0.10-2", "3").name).isEqualTo("2.0.10-2")
        assertThat(ReleaseVersions.resolve("v10.0.0-rc1", "3").name).isEqualTo("10.0.0-rc1")
    }

    @Test
    fun `a build given neither is the development version with the codes of run one`() {
        val development = ReleaseVersion("0.0.0-dev", phoneVersionCode = 1, watchVersionCode = 1_000_000_001)

        assertThat(ReleaseVersions.resolve(tag = null, runNumber = null)).isEqualTo(development)
        assertThat(ReleaseVersions.resolve(tag = "", runNumber = " ")).isEqualTo(development)
        assertThat(ReleaseVersions.DEVELOPMENT).isEqualTo(development)
    }

    @Test
    fun `a release never takes a default for the half it was not given`() {
        val noRun = assertThrows(InvalidUserDataException::class.java) { ReleaseVersions.resolve("v1.2.3", null) }
        assertThat(noRun).hasMessageThat().contains("has only ${ReleaseVersions.TAG_PROPERTY}")

        val noTag = assertThrows(InvalidUserDataException::class.java) { ReleaseVersions.resolve(null, "12") }
        assertThat(noTag).hasMessageThat().contains("has only ${ReleaseVersions.RUN_NUMBER_PROPERTY}")
    }

    @Test
    fun `a tag of any other shape is refused`() {
        val malformed = listOf(
            "1.2.3", // no v
            "V1.2.3",
            "v1.2",
            "v1.2.3.4",
            "v01.2.3", // leading zero
            "v1.02.3",
            "v1.2.03",
            "v1.2.3-", // empty suffix
            "v1.2.3-Beta", // upper case
            "v1.2.3-beta..1",
            "v1.2.3+build.5",
            "v1.2.3 beta",
            "v1.2.3\nv1.2.4",
            "refs/tags/v1.2.3",
            "v1.2.3-\$(touch x)",
            "v1.2.3-" + "a".repeat(40), // too long
        )
        for (tag in malformed) {
            val error = assertThrows(tag, InvalidUserDataException::class.java) { ReleaseVersions.resolve(tag, "1") }
            assertThat(error).hasMessageThat().contains("is not v<major>.<minor>.<patch>")
        }
    }

    @Test
    fun `surrounding whitespace is not part of the tag`() {
        assertThat(ReleaseVersions.resolve(" v1.2.3 ", " 4 ").name).isEqualTo("1.2.3")
    }

    @Test
    fun `a run number outside one to the watch's offset is refused`() {
        for (run in listOf("0", "-1", "01", "1.5", "x", "1000000000", "99999999999999999999")) {
            val error = assertThrows(run, InvalidUserDataException::class.java) { ReleaseVersions.resolve("v1.0.0", run) }
            assertThat(error).hasMessageThat().contains("is not a whole number from 1 to 999999999")
        }
    }

    @Test
    fun `the phone and watch codes never meet and stay under Play's maximum`() {
        val first = ReleaseVersions.resolve("v1.0.0", "1")
        val last = ReleaseVersions.resolve("v1.0.0", ReleaseVersions.MAX_RUN_NUMBER.toString())

        assertThat(last.phoneVersionCode).isLessThan(first.watchVersionCode)
        assertThat(last.watchVersionCode).isAtMost(ReleaseVersions.PLAY_MAX_VERSION_CODE)
        assertThat(first.phoneVersionCode).isAtLeast(1)
    }

    @Test
    fun `each form factor's codes rise with the run number`() {
        val earlier = ReleaseVersions.resolve("v1.0.0", "41")
        val later = ReleaseVersions.resolve("v1.0.0", "42")

        assertThat(later.phoneVersionCode).isGreaterThan(earlier.phoneVersionCode)
        assertThat(later.watchVersionCode).isGreaterThan(earlier.watchVersionCode)
    }
}
