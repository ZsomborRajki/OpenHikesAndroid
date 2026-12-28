package app.openhikes.feature.settings

import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.model.AppBuildInfo
import app.openhikes.core.testing.FakeMotionSensorAccess
import app.openhikes.core.testing.android.FakeBackgroundTrailTracking
import app.openhikes.core.testing.android.FakeDriveSync
import app.openhikes.core.testing.android.FakeHealthConnectGateway
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeKeptTileStore
import app.openhikes.core.testing.android.FakeLibraryBackupRepository
import app.openhikes.core.testing.android.FakeMapCacheRepository
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository

internal fun createTestSettingsViewModel(
    repository: UserSettingsRepository = FakeUserSettingsRepository(),
    hikeRepository: FakeHikeRepository = FakeHikeRepository(),
    libraryBackupRepository: FakeLibraryBackupRepository = FakeLibraryBackupRepository(),
    healthConnectGateway: FakeHealthConnectGateway = FakeHealthConnectGateway(),
    motionSensorAccess: FakeMotionSensorAccess = FakeMotionSensorAccess(),
    trailWalkController: FakeTrailWalkController = FakeTrailWalkController()
): SettingsViewModel = SettingsViewModel(
    userSettingsRepository = repository,
    offlineCountryRepository = FakeOfflineCountryRepository(),
    hikeRepository = hikeRepository,
    libraryBackupRepository = libraryBackupRepository,
    driveSync = FakeDriveSync(),
    mapCacheRepository = FakeMapCacheRepository(),
    appBuildInfo = AppBuildInfo(versionName = "0.1.0", versionCode = 1),
    healthConnectGateway = healthConnectGateway,
    motionSensorAccess = motionSensorAccess,
    backgroundTrailTracking = FakeBackgroundTrailTracking(),
    keptTileStore = FakeKeptTileStore(),
    trailWalkController = trailWalkController
)
