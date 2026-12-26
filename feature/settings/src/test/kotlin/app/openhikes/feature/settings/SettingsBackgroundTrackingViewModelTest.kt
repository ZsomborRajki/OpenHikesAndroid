package app.openhikes.feature.settings

import app.openhikes.core.model.AppBuildInfo
import app.openhikes.core.model.ArmedTrail
import app.openhikes.core.model.BackgroundAllowances
import app.openhikes.core.model.BackgroundLocationAccess
import app.openhikes.core.model.BackgroundTrailTrackingStatus
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailArming
import app.openhikes.core.testing.FakeMotionSensorAccess
import app.openhikes.core.testing.MainDispatcherRule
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
import app.openhikes.core.ui.navigation.SettingsCategory
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsBackgroundTrackingViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repository = FakeUserSettingsRepository()
    private val tracking = FakeBackgroundTrailTracking(TrailArming(access = BackgroundLocationAccess.WHILE_IN_USE))

    @Test
    fun itStartsOffAndAsksNothingUntilTheHikerTurnsItOn() = runTest {
        val viewModel = observedViewModel()

        assertThat(repository.currentSettings.backgroundTrailTrackingEnabled).isFalse()
        assertThat(viewModel.uiState.value.backgroundTracking.showsDisclosure).isFalse()
        assertThat(viewModel.uiState.value.backgroundLocationPrompt).isNull()
    }

    @Test
    fun turningItOnExplainsFirstAndAsksAndroidOnlyAfterContinue() = runTest {
        val viewModel = observedViewModel()

        viewModel.onBackgroundTrailTrackingChange(true)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.backgroundTracking.showsDisclosure).isTrue()
        assertThat(viewModel.uiState.value.backgroundLocationPrompt).isNull()
        assertThat(repository.currentSettings.backgroundTrailTrackingEnabled).isFalse()

        viewModel.onBackgroundTrackingDisclosureContinue()
        advanceUntilIdle()
        val prompt = viewModel.uiState.value.backgroundLocationPrompt
        assertThat(prompt).isNotNull()
        assertThat(viewModel.uiState.value.backgroundTracking.showsDisclosure).isFalse()
        assertThat(repository.currentSettings.backgroundTrailTrackingEnabled).isTrue()

        viewModel.onBackgroundLocationPromptHandled(requireNotNull(prompt).id)
        viewModel.onBackgroundLocationResult()
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.backgroundLocationPrompt).isNull()
        assertThat(tracking.refreshCount).isAtLeast(1)
    }

    @Test
    fun notNowLeavesTheSwitchOffAndAsksNothing() = runTest {
        val viewModel = observedViewModel()

        viewModel.onBackgroundTrailTrackingChange(true)
        viewModel.onBackgroundTrackingDisclosureDismiss()
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.backgroundTracking.showsDisclosure).isFalse()
        assertThat(viewModel.uiState.value.backgroundLocationPrompt).isNull()
        assertThat(repository.currentSettings.backgroundTrailTrackingEnabled).isFalse()
    }

    @Test
    fun withLocationAlreadyAllowedAllTheTimeItTurnsOnWithoutAsking() = runTest {
        tracking.setArming(TrailArming(access = BackgroundLocationAccess.ALL_THE_TIME))
        val viewModel = observedViewModel()

        viewModel.onBackgroundTrailTrackingChange(true)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.backgroundTracking.showsDisclosure).isFalse()
        assertThat(viewModel.uiState.value.backgroundLocationPrompt).isNull()
        assertThat(repository.currentSettings.backgroundTrailTrackingEnabled).isTrue()
    }

    @Test
    fun withLocationAllowedButNotificationsOffTurningItOnAsksForNotifications() = runTest {
        tracking.setArming(
            TrailArming(
                access = BackgroundLocationAccess.ALL_THE_TIME,
                allowances = BackgroundAllowances(notifications = false, batteryUnrestricted = true)
            )
        )
        val viewModel = observedViewModel()

        viewModel.onBackgroundTrailTrackingChange(true)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.backgroundTracking.showsDisclosure).isFalse()
        assertThat(viewModel.uiState.value.backgroundLocationPrompt).isNotNull()
        assertThat(repository.currentSettings.backgroundTrailTrackingEnabled).isTrue()
    }

    @Test
    fun theRowSaysNotificationsAreOffRatherThanClaimingToWatch() = runTest {
        val viewModel = observedViewModel()

        tracking.setArming(
            TrailArming(
                isSwitchOn = true,
                access = BackgroundLocationAccess.ALL_THE_TIME,
                allowances = BackgroundAllowances(notifications = false, batteryUnrestricted = true)
            )
        )
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.backgroundTracking.status)
            .isEqualTo(BackgroundTrailTrackingStatus.NEEDS_NOTIFICATIONS)
    }

    @Test
    fun notificationsOffIsKnownWithTheSwitchOffToo() = runTest {
        val viewModel = observedViewModel()
        assertThat(viewModel.uiState.value.backgroundTracking.notificationsAllowed).isTrue()

        tracking.setArming(
            TrailArming(allowances = BackgroundAllowances(notifications = false, batteryUnrestricted = true))
        )
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.backgroundTracking.notificationsAllowed).isFalse()
    }

    @Test
    fun theSafetyAlertsBlockedAreSaidToo() = runTest {
        val viewModel = observedViewModel()

        tracking.setArming(TrailArming(allowances = BackgroundAllowances.ALL.copy(safetyAlerts = false)))
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.backgroundTracking.notificationsAllowed).isFalse()
    }

    @Test
    fun turningItOffStoresItOffAtOnce() = runTest {
        repository.setBackgroundTrailTrackingEnabled(true)
        val viewModel = observedViewModel()

        viewModel.onBackgroundTrailTrackingChange(false)
        advanceUntilIdle()

        assertThat(repository.currentSettings.backgroundTrailTrackingEnabled).isFalse()
        assertThat(viewModel.uiState.value.backgroundTracking.showsDisclosure).isFalse()
    }

    @Test
    fun theRowShowsWhatStopsItOrWhichTrailItWatchesFor() = runTest {
        val viewModel = observedViewModel()

        tracking.setArming(TrailArming(isSwitchOn = true, access = BackgroundLocationAccess.WHILE_IN_USE))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.backgroundTracking.status)
            .isEqualTo(BackgroundTrailTrackingStatus.NEEDS_LOCATION_ALL_THE_TIME)

        val trail = Hike(
            id = HikeId("ridge"),
            title = "Ridge Walk",
            distanceMeters = 1_000.0,
            dateEpochMillis = 0L,
            route = (0..4).map { RouteCoordinate(latitude = 47.0 + it * 0.001, longitude = 11.0) }
        )
        tracking.setArming(
            TrailArming(
                isSwitchOn = true,
                access = BackgroundLocationAccess.ALL_THE_TIME,
                armed = ArmedTrail.of(trail, nowEpochMillis = 0L)
            )
        )
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.backgroundTracking.status).isEqualTo(BackgroundTrailTrackingStatus.WATCHING)
        assertThat(viewModel.uiState.value.backgroundTracking.watchedTrailTitle).isEqualTo("Ridge Walk")
    }

    @Test
    fun comingBackToSettingsReadsAndroidsGrantAgain() = runTest {
        val viewModel = observedViewModel()
        val before = tracking.refreshCount

        viewModel.onResume(SettingsCategory.NOTIFICATIONS)

        assertThat(tracking.refreshCount).isEqualTo(before + 1)
    }

    private fun TestScope.observedViewModel(): SettingsViewModel {
        val viewModel = SettingsViewModel(
            userSettingsRepository = repository,
            offlineCountryRepository = FakeOfflineCountryRepository(),
            hikeRepository = FakeHikeRepository(),
            libraryBackupRepository = FakeLibraryBackupRepository(),
            driveSync = FakeDriveSync(),
            mapCacheRepository = FakeMapCacheRepository(),
            appBuildInfo = AppBuildInfo(versionName = "0.1.0", versionCode = 1),
            healthConnectGateway = FakeHealthConnectGateway(),
            motionSensorAccess = FakeMotionSensorAccess(),
            backgroundTrailTracking = tracking,
            keptTileStore = FakeKeptTileStore(),
            trailWalkController = FakeTrailWalkController()
        )
        backgroundScope.launch { viewModel.uiState.collect {} }
        advanceUntilIdle()
        return viewModel
    }
}
