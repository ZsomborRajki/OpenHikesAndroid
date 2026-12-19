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
    fun cleartextTrafficBreaksTheRecordsWord() {
        val differences = PlayManifestNetworkTrust.differences(manifest("""android:usesCleartextTraffic="true""""))

        assertThat(differences).containsExactly(
            "The release manifest allows cleartext traffic, but the record says every request uses HTTPS"
        )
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
