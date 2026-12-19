package app.openhikes.core.testing

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class PlayManifestInventoryTest {
    @Test
    fun mergedManifestGivesItsPermissionsForegroundServiceTypesAndExportedComponents() {
        val inventory = PlayManifestInventory.fromMergedManifest(MANIFEST)

        assertThat(inventory.permissions).containsExactly(
            "android.permission.INTERNET",
            "android.permission.ACCESS_FINE_LOCATION",
            "android.permission.FOREGROUND_SERVICE_LOCATION"
        )
        assertThat(inventory.foregroundServices).containsExactly("app.example.Recording (dataSync, location)")
        assertThat(inventory.exportedComponents)
            .containsExactly("app.example.Main", "app.example.Alias", "app.example.Old")
    }

    @Test
    fun recordGivesTheRowsOfItsOwnSectionOnly() {
        val inventory = PlayManifestInventory.fromRecord(RECORD, "phone")

        assertThat(inventory).isEqualTo(PlayManifestInventory.fromMergedManifest(MANIFEST))
        assertThat(PlayManifestInventory.fromRecord(RECORD, "watch").permissions)
            .containsExactly("android.permission.VIBRATE")
    }

    @Test
    fun aMisspelledKindFailsNamingTheRowInsteadOfBeingSkipped() {
        val row = "| Permissions | `android.permission.INTERNET` | The map |"

        val failure = assertThrows(IllegalArgumentException::class.java) {
            PlayManifestInventory.fromRecord(section(row), "phone")
        }

        assertThat(failure).hasMessageThat().contains(row)
        assertThat(failure).hasMessageThat().contains("its Kind is “Permissions”")
    }

    @Test
    fun aNameCellWithoutOneBacktickedNameFailsNamingTheRowAndWhatItHolds() {
        val twoNames = "| Permission | `android.permission.WAKE_LOCK` (from `WorkManager`) | Jobs |"
        val noName = "| Exported | app.example.Main | Launcher |"

        val tooMany = assertThrows(IllegalArgumentException::class.java) {
            PlayManifestInventory.fromRecord(section(twoNames), "phone")
        }
        val none = assertThrows(IllegalArgumentException::class.java) {
            PlayManifestInventory.fromRecord(section(noName), "phone")
        }

        assertThat(tooMany).hasMessageThat().contains(twoNames)
        assertThat(tooMany).hasMessageThat().endsWith("`android.permission.WAKE_LOCK`, `WorkManager`")
        assertThat(none).hasMessageThat().contains(noName)
        assertThat(none).hasMessageThat().endsWith("holds none")
    }

    @Test
    fun aForegroundServiceWithoutATypeFailsNamingTheRow() {
        val row = "| Foreground service | `app.example.Recording` | Recording |"

        val failure = assertThrows(IllegalArgumentException::class.java) {
            PlayManifestInventory.fromRecord(section(row), "phone")
        }

        assertThat(failure).hasMessageThat().contains(row)
    }

    @Test
    fun differencesNameWhatToAddAndWhatToRemove() {
        val manifest = PlayManifestInventory(
            permissions = setOf("android.permission.CAMERA", "android.permission.INTERNET"),
            foregroundServices = setOf("app.example.Rec (location)"),
            exportedComponents = emptySet()
        )
        val record = PlayManifestInventory(
            permissions = setOf("android.permission.INTERNET"),
            foregroundServices = setOf("app.example.Rec (dataSync)"),
            exportedComponents = setOf("app.example.Gone")
        )

        assertThat(manifest.differencesFrom(record)).containsExactly(
            "Permission android.permission.CAMERA is in the release manifest but has no row: add one",
            "Foreground service app.example.Rec (location) is in the release manifest but has no row: add one",
            "Foreground service app.example.Rec (dataSync) has a row but is not in the release manifest: remove it",
            "Exported app.example.Gone has a row but is not in the release manifest: remove it"
        ).inOrder()
        assertThat(manifest.differencesFrom(manifest)).isEmpty()
    }

    private companion object {
        fun section(row: String): String = """
            <!-- inventory:phone -->
            | Kind | Name | Why |
            |---|---|---|
            $row
            <!-- /inventory:phone -->
        """.trimIndent()

        val MANIFEST = """
            <manifest xmlns:android="http://schemas.android.com/apk/res/android" package="app.example">
                <uses-permission android:name="android.permission.INTERNET" />
                <uses-permission-sdk-23 android:name="android.permission.ACCESS_FINE_LOCATION" />
                <uses-permission android:name="android.permission.FOREGROUND_SERVICE_LOCATION" />
                <permission android:name="app.example.OWN" android:protectionLevel="signature" />
                <application>
                    <activity android:name="app.example.Main" android:exported="true" />
                    <activity-alias android:name="app.example.Alias" android:exported="true" />
                    <activity android:name="app.example.Hidden" android:exported="false">
                        <intent-filter><action android:name="android.intent.action.VIEW" /></intent-filter>
                    </activity>
                    <receiver android:name="app.example.Old">
                        <intent-filter><action android:name="android.intent.action.BOOT_COMPLETED" /></intent-filter>
                    </receiver>
                    <service
                        android:name="app.example.Recording"
                        android:exported="false"
                        android:foregroundServiceType="location|dataSync" />
                    <service android:name="app.example.Plain" />
                </application>
            </manifest>
        """.trimIndent()

        val RECORD = """
            # Record

            <!-- inventory:phone -->
            | Kind | Name | Why |
            |---|---|---|
            | Permission | `android.permission.INTERNET` | The map, with `tiles.example` |
            | Permission | `android.permission.ACCESS_FINE_LOCATION` | Recording |
            | Permission | `android.permission.FOREGROUND_SERVICE_LOCATION` | Recording |
            | Foreground service | `app.example.Recording` (`location`, `dataSync`) | Recording |
            | Exported | `app.example.Main` | Launcher |
            | Exported | `app.example.Alias` | A link |
            | Exported | `app.example.Old` | Boot |
            <!-- /inventory:phone -->

            | Permission | `android.permission.CAMERA` | Outside every inventory |

            <!-- inventory:watch -->
            | Permission | `android.permission.VIBRATE` | Junction taps |
            <!-- /inventory:watch -->
        """.trimIndent()
    }
}
