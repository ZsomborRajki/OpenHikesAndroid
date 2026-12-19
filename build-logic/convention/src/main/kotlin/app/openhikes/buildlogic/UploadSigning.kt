package app.openhikes.buildlogic

import com.android.build.api.dsl.ApplicationExtension
import org.gradle.api.InvalidUserDataException
import org.gradle.api.Project
import java.io.File

/**
 * The upload key a release is signed with, by the owner's decision on issue #296: Google Play App
 * Signing holds the key the apps reach phones and watches with, and the release workflow signs both
 * bundles with an upload key kept in GitHub secrets, never in the repository.
 *
 * Its `toString()` names the keystore's alias only, so nothing that logs it prints a password.
 */
class UploadKey(val storeFile: File, val storePassword: String, val keyAlias: String, val keyPassword: String) {
    override fun toString(): String = "UploadKey(alias=$keyAlias)"
}

/**
 * Reads the upload key from the environment, never from a file in the checkout or a Gradle
 * property: the variables reach only the workflow step that builds a bundle, and a property on the
 * command line would show in the job summary and the process list.
 *
 * - **None set** (every local, pull-request, test, and benchmark build): `release` has no signing
 *   config, so `assembleRelease` writes `*-release-unsigned.apk` and `bundleRelease` an unsigned
 *   bundle, and nothing fails or warns.
 * - **All set:** `release` in `:app` and `:wear` is signed with the key, so both bundles carry the
 *   one upload key Play knows the app by. `:app`'s `benchmarkRelease` copies `release` and then
 *   takes the debug key back, so the minified release journey still installs.
 * - **Some set** fails configuration, naming the missing variables (never a value): a release with
 *   a secret missing must stop, not ship unsigned. [KEY_PASSWORD] is the exception: it defaults to
 *   the store password, as a PKCS12 keystore (`keytool`'s default) has only one.
 */
object UploadSigning {
    const val STORE_FILE = "OPENHIKES_UPLOAD_STORE_FILE"
    const val STORE_PASSWORD = "OPENHIKES_UPLOAD_STORE_PASSWORD"
    const val KEY_ALIAS = "OPENHIKES_UPLOAD_KEY_ALIAS"
    const val KEY_PASSWORD = "OPENHIKES_UPLOAD_KEY_PASSWORD"

    /** The signing config `release` takes when the upload key is set. */
    const val SIGNING_CONFIG_NAME = "upload"

    /**
     * The upload key [environment] describes, or `null` when it sets none of the variables. A blank
     * value counts as unset, as GitHub passes a secret that does not exist as an empty string.
     *
     * @throws InvalidUserDataException when only some are set, or the keystore file is missing.
     */
    fun fromEnvironment(environment: (String) -> String?): UploadKey? {
        fun read(name: String) = environment(name)?.takeIf(String::isNotBlank)
        val storePath = read(STORE_FILE)
        val storePassword = read(STORE_PASSWORD)
        val keyAlias = read(KEY_ALIAS)
        val keyPassword = read(KEY_PASSWORD)
        if (storePath == null && storePassword == null && keyAlias == null && keyPassword == null) return null
        if (storePath == null || storePassword == null || keyAlias == null) {
            val missing = mapOf(STORE_FILE to storePath, STORE_PASSWORD to storePassword, KEY_ALIAS to keyAlias)
                .filterValues { it == null }.keys
            throw InvalidUserDataException(
                "The upload key is only partly set: ${missing.joinToString()} " +
                    "${if (missing.size == 1) "is" else "are"} missing. Set $STORE_FILE, $STORE_PASSWORD and " +
                    "$KEY_ALIAS (and $KEY_PASSWORD if it differs from the store password), or none of them " +
                    "for an unsigned build."
            )
        }
        val storeFile = File(storePath)
        if (!storeFile.isFile) throw InvalidUserDataException("$STORE_FILE names no keystore file.")
        return UploadKey(storeFile, storePassword, keyAlias, keyPassword ?: storePassword)
    }
}

/** Signs this app's `release` build type with the upload key, when the environment holds one. */
internal fun Project.configureUploadSigning(extension: ApplicationExtension) {
    val key = UploadSigning.fromEnvironment { name -> providers.environmentVariable(name).orNull } ?: return
    val upload = extension.signingConfigs.create(UploadSigning.SIGNING_CONFIG_NAME)
    upload.storeFile = key.storeFile
    upload.storePassword = key.storePassword
    upload.keyAlias = key.keyAlias
    upload.keyPassword = key.keyPassword
    extension.buildTypes.getByName("release").signingConfig = upload
}
