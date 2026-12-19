package app.openhikes.core.testing

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PlayManifestNetworkTrustTest {
    @Test
    fun aManifestTrustingOnlyTheSystemOverHttpsKeepsTheRecordsWord() {
        assertThat(PlayManifestNetworkTrust.differences(manifest(""))).isEmpty()
        assertThat(PlayManifestNetworkTrust.differences(manifest("""android:usesCleartextTraffic="false""""))).isEmpty()
    }

    @Test
    fun aNetworkSecurityConfigBreaksTheRecordsWordNamingIt() {
        val differences = PlayManifestNetworkTrust.differences(
            manifest("""android:networkSecurityConfig="@xml/release_journey_network_security_config"""")
        )

        assertThat(differences).hasSize(1)
        assertThat(differences.single()).contains("@xml/release_journey_network_security_config")
    }

    @Test
    fun aLiteralFalseInAnyCaseKeepsTheRecordsWord() {
        listOf("False", "FALSE").forEach { value ->
            assertThat(
                PlayManifestNetworkTrust.differences(manifest("""android:usesCleartextTraffic="$value""""))
            ).isEmpty()
        }
    }

    @Test
    fun cleartextTrafficInAnyCaseBreaksTheRecordsWord() {
        listOf("true", "True", "TRUE").forEach { value ->
            val differences = PlayManifestNetworkTrust.differences(
                manifest("""android:usesCleartextTraffic="$value"""")
            )

            assertThat(differences).containsExactly(
                "The release manifest allows cleartext traffic ($value), but the record says every request uses HTTPS"
            )
        }
    }

    @Test
    fun aCleartextSettingByReferenceBreaksTheRecordsWordAsUncheckable() {
        listOf("@bool/cleartext", "?attr/cleartext").forEach { value ->
            val differences = PlayManifestNetworkTrust.differences(
                manifest("""android:usesCleartextTraffic="$value"""")
            )

            assertThat(differences).hasSize(1)
            assertThat(differences.single()).contains("the reference $value, which cannot be checked here")
        }
    }

    private fun manifest(applicationAttributes: String): String = """
        <manifest xmlns:android="http://schemas.android.com/apk/res/android" package="app.example">
            <uses-permission android:name="android.permission.INTERNET" />
            <application android:allowBackup="false" $applicationAttributes>
                <activity android:name="app.example.Main" android:exported="true" />
            </application>
        </manifest>
    """.trimIndent()
}
