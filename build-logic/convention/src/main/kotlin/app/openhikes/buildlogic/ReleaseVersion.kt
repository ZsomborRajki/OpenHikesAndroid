package app.openhikes.buildlogic

import com.android.build.api.dsl.ApplicationExtension
import org.gradle.api.InvalidUserDataException
import org.gradle.api.Project

/** The two apps Google Play holds under the shared application ID `app.openhikes`. */
enum class FormFactor { PHONE, WATCH }

/** The version name both apps show and the version code each one is uploaded with. */
data class ReleaseVersion(val name: String, val phoneVersionCode: Int, val watchVersionCode: Int) {
    fun versionCode(formFactor: FormFactor): Int = when (formFactor) {
        FormFactor.PHONE -> phoneVersionCode
        FormFactor.WATCH -> watchVersionCode
    }
}

/**
 * Version names and codes for the phone and watch apps, by the owner's decision on issue #296: the
 * name comes from the release tag, the code from the release workflow's run number, and the watch's
 * code is offset from the phone's.
 *
 * - **The tag** is `v` and a version: `v1.2.3`, optionally with a lower-case suffix after a hyphen
 *   (`v1.2.3-beta.1`, `v1.2.3-2`), each number without leading zeros. The name is the tag without
 *   its `v`. Anything else fails configuration, so a release workflow started by a malformed tag
 *   stops before it builds anything.
 * - **The codes.** Google Play wants a different version code for every artifact it holds under
 *   one application ID, across form factors, and refuses anything above [PLAY_MAX_VERSION_CODE].
 *   The phone's code is the run number itself; the watch's is [WATCH_VERSION_CODE_OFFSET] above
 *   it. The phone's codes stay below the offset and the watch's above it, so the two never meet,
 *   and the watch's top, 1,999,999,999, stays under Play's maximum: [MAX_RUN_NUMBER] runs, a
 *   thousand a day for over two thousand years (dry runs count too). Each form factor's codes rise
 *   with every run, as updates need. Google's Wear OS packaging guide asks for exactly this: a
 *   watch version code unique across form factors, from a scheme of its own
 *   (https://developer.android.com/training/wearables/packaging#unique-version-code).
 * - **A re-run** of the same workflow run keeps its run number, so it uploads the same codes: Play
 *   accepts them only if the first attempt never committed, and otherwise refuses them as already
 *   used. A new release needs a new run (a new tag).
 * - **Run numbers are per workflow file.** Renaming `.github/workflows/release.yml` starts them at 1
 *   again, below codes Play already holds; raise the phone's codes by an offset of their own (and
 *   say so here) before that happens.
 * - **A build given neither** (every local and pull-request build) is [DEVELOPMENT]: a fixed name
 *   that says it is no release, and the codes of run 1, so nothing in the build changes from one
 *   build to the next. Given one without the other, it fails: a release never takes a default.
 */
object ReleaseVersions {
    /** Gradle property carrying the release tag, such as `v1.2.3`. */
    const val TAG_PROPERTY = "openhikes.release.tag"

    /** Gradle property carrying the release workflow's run number (`GITHUB_RUN_NUMBER`). */
    const val RUN_NUMBER_PROPERTY = "openhikes.release.runNumber"

    /** The highest version code Google Play accepts. */
    const val PLAY_MAX_VERSION_CODE = 2_100_000_000

    /** How far above the phone's version code the watch's sits. */
    const val WATCH_VERSION_CODE_OFFSET = 1_000_000_000

    /** The highest run number whose phone code stays below the watch's range. */
    const val MAX_RUN_NUMBER = WATCH_VERSION_CODE_OFFSET - 1

    private const val MAX_TAG_LENGTH = 40
    private const val MAX_ECHOED_RUN_NUMBER_LENGTH = 20

    val DEVELOPMENT = forRun(name = "0.0.0-dev", runNumber = 1)

    private val TAG = Regex("""v((?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)(?:-[0-9a-z]+(?:\.[0-9a-z]+)*)?)""")
    private val RUN_NUMBER = Regex("""[1-9][0-9]{0,8}""")

    /**
     * The version for a release [tag] and the release workflow's [runNumber], or [DEVELOPMENT] when
     * both are absent or blank.
     *
     * @throws InvalidUserDataException when only one is given, or either is malformed.
     */
    fun resolve(tag: String?, runNumber: String?): ReleaseVersion {
        val givenTag = tag?.trim().orEmpty()
        val givenRun = runNumber?.trim().orEmpty()
        if (givenTag.isEmpty() && givenRun.isEmpty()) return DEVELOPMENT
        if (givenTag.isEmpty() || givenRun.isEmpty()) {
            throw InvalidUserDataException(
                "A release build needs both $TAG_PROPERTY and $RUN_NUMBER_PROPERTY; " +
                    "this one has only ${if (givenTag.isEmpty()) RUN_NUMBER_PROPERTY else TAG_PROPERTY}."
            )
        }
        val name = TAG.matchEntire(givenTag)?.groupValues?.get(1)
        if (name == null || givenTag.length > MAX_TAG_LENGTH) {
            throw InvalidUserDataException(
                "The release tag '${givenTag.take(MAX_TAG_LENGTH)}' is not v<major>.<minor>.<patch>, " +
                    "optionally with a lower-case suffix such as -beta.1 (for example v1.2.3 or v1.2.3-rc.1), " +
                    "at most $MAX_TAG_LENGTH characters. Delete it and push a tag of that shape."
            )
        }
        if (!RUN_NUMBER.matches(givenRun)) {
            throw InvalidUserDataException(
                "The run number '${givenRun.take(MAX_ECHOED_RUN_NUMBER_LENGTH)}' is not a whole number " +
                    "from 1 to $MAX_RUN_NUMBER."
            )
        }
        return forRun(name, givenRun.toInt())
    }

    private fun forRun(name: String, runNumber: Int) = ReleaseVersion(
        name = name,
        phoneVersionCode = runNumber,
        watchVersionCode = WATCH_VERSION_CODE_OFFSET + runNumber,
    )
}

/** The version this build was asked for, from [ReleaseVersions.TAG_PROPERTY] and [ReleaseVersions.RUN_NUMBER_PROPERTY]. */
internal fun Project.requestedReleaseVersion(): ReleaseVersion = ReleaseVersions.resolve(
    tag = providers.gradleProperty(ReleaseVersions.TAG_PROPERTY).orNull,
    runNumber = providers.gradleProperty(ReleaseVersions.RUN_NUMBER_PROPERTY).orNull,
)

/** Stamps the requested version on every variant of this [formFactor]'s app. */
internal fun Project.configureReleaseVersion(extension: ApplicationExtension, formFactor: FormFactor) {
    val version = requestedReleaseVersion()
    extension.defaultConfig.versionName = version.name
    extension.defaultConfig.versionCode = version.versionCode(formFactor)
}
