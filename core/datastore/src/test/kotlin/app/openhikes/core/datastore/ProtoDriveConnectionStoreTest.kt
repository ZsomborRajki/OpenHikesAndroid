package app.openhikes.core.datastore

import androidx.datastore.core.DataStoreFactory
import app.openhikes.core.model.DriveAccount
import app.openhikes.core.model.DriveConnection
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProtoDriveConnectionStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun newOrIncompletePreferencesNeverGrantAccessAndDisconnectClearsOnlyDrive() = runTest {
        val file = tempFolder.newFile()
        val prefs = DataStoreFactory.create(UserPreferencesSerializer, scope = backgroundScope) { file }
        val store = ProtoDriveConnectionStore(prefs)
        val settings = OpenHikesPreferencesDataSource(prefs, TestClock()).userSettings
        assertThat(store.read()).isNull()
        prefs.updateData {
            it.copy {
                driveEmail = "legacy@example.org"
                keepScreenAwake = true
            }
        }
        assertThat(store.read()).isNull()
        val linked = DriveConnection(DriveAccount("id", "hiker@example.org"), "phone", 123L)
        assertThat(settings.first().driveSyncEnabled).isFalse()
        store.write(linked)
        assertThat(settings.first().driveSyncEnabled).isTrue()
        assertThat(ProtoDriveConnectionStore(prefs).read()).isEqualTo(linked)
        val otherSettings = prefs.data.first().copy {
            clearDriveEmail()
            clearDriveReplica()
            clearDriveAccountId()
            clearDriveLastSyncedMillis()
        }
        store.write(null)
        assertThat(settings.first().driveSyncEnabled).isFalse()
        assertThat(store.read()).isNull()
        assertThat(prefs.data.first()).isEqualTo(otherSettings)
    }
}
