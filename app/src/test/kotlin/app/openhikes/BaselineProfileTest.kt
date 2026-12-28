package app.openhikes

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * Says when the checked-in Baseline Profile (`:baselineprofile`) has fallen behind the app. A rule for a
 * class that was renamed or removed compiles nothing and fails nothing, so without this a profile
 * would wear out unseen, one refactoring at a time.
 *
 * It cannot tell that the launch now runs code the profile has never seen: only a new recording can,
 * which is why cutting a release starts with one (`docs/releasing.md`).
 */
class BaselineProfileTest {
    @Test
    fun theProfileStillNamesTheAppsOwnClasses() {
        assertCurrentProfile(File(PROFILE).readLines()) { name ->
            javaClass.classLoader?.getResource("$name.class") != null
        }
    }

    @Test
    fun twoMissingClassesAreAllowedOutOfTwentyButNotNineteen() {
        val present = listOf("app/openhikes/MainActivity") + (1..17).map { "app/openhikes/Present$it" }
        val missing = listOf("app/openhikes/GoneA", "app/openhikes/GoneB")
        val rules = (missing + present).map { "L$it;" }

        assertCurrentProfile(rules, present::contains)
        val failure = assertThrows(AssertionError::class.java) {
            assertCurrentProfile(rules.dropLast(1), present::contains)
        }
        assertThat(failure).hasMessageThat().contains("2 are gone")
    }

    @Test
    fun emptyAndMalformedProfilesFailEvenWithoutMissingClasses() {
        for (rules in listOf(emptyList(), listOf("Lapp/openhikes/MainActivity"))) {
            val failure = assertThrows(AssertionError::class.java) {
                assertCurrentProfile(rules) { true }
            }
            assertThat(failure).hasMessageThat().contains("app/openhikes/MainActivity")
        }
    }

    private fun assertCurrentProfile(rules: List<String>, classExists: (String) -> Boolean) {
        val named = rules
            .mapNotNull { rule -> OWN_CLASS.find(rule)?.groupValues?.get(1) }
            // D8 makes these for lambdas and desugaring, and numbers them anew in each build.
            .filterNot { name -> "$$" in name || "$-" in name }
            .toSet()
        assertThat(named).contains("app/openhikes/MainActivity")

        val gone = named.filterNot(classExists)
        assertWithMessage(
            "Of the ${named.size} classes of the app's in $PROFILE, ${gone.size} are gone, among them " +
                "${gone.take(SHOWN)}. Record it again: ./gradlew :app:generateReleaseBaselineProfile"
        ).that(gone.size * PERCENT).isAtMost(named.size * MAX_GONE_PERCENT)
    }

    private companion object {
        // Unit tests run in the module's folder.
        const val PROFILE = "src/release/generated/baselineProfiles/baseline-prof.txt"

        // [HSP]Lapp/openhikes/MainActivity;->onCreate(Landroid/os/Bundle;)V, or the class alone.
        val OWN_CLASS = Regex("""^[HSP]*L(app/openhikes/[^;]+);""")

        // A rename costs only its own rules, so a few may go before a recording is due.
        const val MAX_GONE_PERCENT = 10L
        const val PERCENT = 100L
        const val SHOWN = 5
    }
}
