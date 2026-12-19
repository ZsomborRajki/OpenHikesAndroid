package app.openhikes.buildlogic

import com.google.common.truth.Truth.assertThat
import org.gradle.api.InvalidUserDataException
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UploadSigningTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `no variables leave the release unsigned`() {
        assertThat(UploadSigning.fromEnvironment { null }).isNull()
    }

    @Test
    fun `blank variables count as unset, as GitHub passes a missing secret`() {
        assertThat(UploadSigning.fromEnvironment { "" }).isNull()
        assertThat(UploadSigning.fromEnvironment { "  " }).isNull()
    }

    @Test
    fun `all variables describe the upload key`() {
        val keystore = temporaryFolder.newFile("upload.p12")
        val environment = mapOf(
            UploadSigning.STORE_FILE to keystore.path,
            UploadSigning.STORE_PASSWORD to "store-secret",
            UploadSigning.KEY_ALIAS to "upload",
            UploadSigning.KEY_PASSWORD to "key-secret",
        )

        val key = checkNotNull(UploadSigning.fromEnvironment(environment::get))

        assertThat(key.storeFile).isEqualTo(keystore)
        assertThat(key.storePassword).isEqualTo("store-secret")
        assertThat(key.keyAlias).isEqualTo("upload")
        assertThat(key.keyPassword).isEqualTo("key-secret")
    }

    @Test
    fun `the key password defaults to the store password, as a PKCS12 keystore has one`() {
        val keystore = temporaryFolder.newFile("upload.p12")
        val environment = mapOf(
            UploadSigning.STORE_FILE to keystore.path,
            UploadSigning.STORE_PASSWORD to "store-secret",
            UploadSigning.KEY_ALIAS to "upload",
            UploadSigning.KEY_PASSWORD to "",
        )

        assertThat(checkNotNull(UploadSigning.fromEnvironment(environment::get)).keyPassword).isEqualTo("store-secret")
    }

    @Test
    fun `a partly set key fails, naming what is missing and printing no value`() {
        val environment = mapOf(
            UploadSigning.STORE_PASSWORD to "store-secret",
            UploadSigning.KEY_PASSWORD to "key-secret",
        )

        val error = assertThrows(InvalidUserDataException::class.java) { UploadSigning.fromEnvironment(environment::get) }

        assertThat(error).hasMessageThat().contains("${UploadSigning.STORE_FILE}, ${UploadSigning.KEY_ALIAS} are missing")
        assertThat(error).hasMessageThat().doesNotContain("store-secret")
        assertThat(error).hasMessageThat().doesNotContain("key-secret")
    }

    @Test
    fun `a key password alone is a partly set key`() {
        val error = assertThrows(InvalidUserDataException::class.java) {
            UploadSigning.fromEnvironment(mapOf(UploadSigning.KEY_PASSWORD to "key-secret")::get)
        }

        assertThat(error).hasMessageThat().contains("only partly set")
    }

    @Test
    fun `a keystore path that names no file fails without printing the path`() {
        val missing = temporaryFolder.root.resolve("nowhere/upload.p12").path
        val environment = mapOf(
            UploadSigning.STORE_FILE to missing,
            UploadSigning.STORE_PASSWORD to "store-secret",
            UploadSigning.KEY_ALIAS to "upload",
        )

        val error = assertThrows(InvalidUserDataException::class.java) { UploadSigning.fromEnvironment(environment::get) }

        assertThat(error).hasMessageThat().isEqualTo("${UploadSigning.STORE_FILE} names no keystore file.")
    }

    @Test
    fun `the key prints no password`() {
        val keystore = temporaryFolder.newFile("upload.p12")
        val environment = mapOf(
            UploadSigning.STORE_FILE to keystore.path,
            UploadSigning.STORE_PASSWORD to "store-secret",
            UploadSigning.KEY_ALIAS to "upload",
        )

        val printed = checkNotNull(UploadSigning.fromEnvironment(environment::get)).toString()

        assertThat(printed).isEqualTo("UploadKey(alias=upload)")
    }
}
