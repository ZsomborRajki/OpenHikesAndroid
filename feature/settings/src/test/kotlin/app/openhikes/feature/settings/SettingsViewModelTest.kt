package app.openhikes.feature.settings

import app.cash.turbine.ReceiveTurbine
import app.cash.turbine.test
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.model.AppBuildInfo
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HealthConnectAvailability
import app.openhikes.core.model.HealthConnectDataType
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LibraryBackupFailure
import app.openhikes.core.model.LibraryBackupOperation
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.model.LibraryBackupState
import app.openhikes.core.model.MotionSensorsDisclosure
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.FakeMotionSensorAccess
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHealthConnectGateway
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeLibraryBackupRepository
import app.openhikes.core.testing.android.FakeMapCacheRepository
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeProEntitlementRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun emitsInitialSettingsAndPersistsEveryPreferenceUpdate() = runTest {
        val repository = FakeUserSettingsRepository()
        val viewModel = createViewModel(repository)

        viewModel.uiState.test {
            val loading = awaitItem()
            assertThat(loading.appVersion).isEqualTo("0.1.0 (1)")
            assertThat(loading.isLoaded).isFalse()

            val initial = awaitItem()
            assertThat(initial.appVersion).isEqualTo("0.1.0 (1)")
            assertThat(initial.isLoaded).isTrue()
            assertThat(initial.settings.autoPauseEnabled).isTrue()
            assertThat(initial.settings.savePhotosToLibrary).isFalse()

            viewModel.onDistanceUnitChange(DistanceUnit.IMPERIAL)
            assertThat(awaitItem().settings.distanceUnit).isEqualTo(DistanceUnit.IMPERIAL)

            viewModel.onAutoPauseChange(false)
            assertThat(awaitItem().settings.autoPauseEnabled).isFalse()

            viewModel.onHikeRemindersChange(false)
            assertThat(awaitItem().settings.hikeRemindersEnabled).isFalse()

            viewModel.onLiveUpdatesChange(false)
            assertThat(awaitItem().settings.liveUpdatesEnabled).isFalse()

            viewModel.onKeepScreenAwakeChange(true)
            assertThat(awaitItem().settings.keepScreenAwake).isTrue()

            viewModel.onSavePhotosToLibraryChange(true)
            assertThat(awaitItem().settings.savePhotosToLibrary).isTrue()

            viewModel.onCommonsPhotosChange(false)
            assertThat(awaitItem().settings.commonsPhotosEnabled).isFalse()

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun surfacesWriteIoExceptionAndRetriesFailedPreferenceSave() = runTest {
        val repository = FakeUserSettingsRepository()
        repository.nextWriteFailure = IOException("Disk full")
        val viewModel = createViewModel(repository)

        viewModel.uiState.test {
            awaitItem() // loading
            val loaded = awaitItem()
            assertThat(loaded.saveError).isNull()
            assertThat(loaded.settings.savePhotosToLibrary).isFalse()

            viewModel.onSavePhotosToLibraryChange(true)
            val errored = awaitItem()
            assertThat(errored.saveError?.failedPreferences)
                .containsExactly(SettingsPreference.SAVE_PHOTOS_TO_LIBRARY)
            assertThat(errored.settings.savePhotosToLibrary).isFalse()

            viewModel.onRetrySave()
            val updated = awaitItem()
            assertThat(updated.settings.savePhotosToLibrary).isTrue()
            val cleared = if (updated.saveError == null) updated else awaitItem()
            assertThat(cleared.saveError).isNull()

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun keepsFailedPreferenceRetryableAfterDifferentPreferenceSaves() = runTest {
        val repository = FakeUserSettingsRepository()
        repository.nextWriteFailure = IOException("Disk full")
        val viewModel = createViewModel(repository)

        viewModel.uiState.test {
            awaitItem() // loading
            awaitItem() // loaded

            viewModel.onSavePhotosToLibraryChange(true)
            val errored = awaitItem()
            assertThat(errored.saveError?.failedPreferences)
                .containsExactly(SettingsPreference.SAVE_PHOTOS_TO_LIBRARY)
            assertThat(errored.settings.savePhotosToLibrary).isFalse()

            viewModel.onAutoPauseChange(false)
            val afterOtherSave = awaitItem()
            assertThat(afterOtherSave.settings.autoPauseEnabled).isFalse()
            assertThat(afterOtherSave.settings.savePhotosToLibrary).isFalse()
            assertThat(afterOtherSave.saveError?.failedPreferences)
                .containsExactly(SettingsPreference.SAVE_PHOTOS_TO_LIBRARY)

            viewModel.onRetrySave()
            val retried = awaitItem()
            assertThat(retried.settings.savePhotosToLibrary).isTrue()
            assertThat(retried.settings.autoPauseEnabled).isFalse()
            val cleared = if (retried.saveError == null) retried else awaitItem()
            assertThat(cleared.saveError).isNull()

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun tracksConcurrentFailuresAcrossDifferentPreferencesWithoutOverwritingRetryCallbacks() = runTest {
        val repository = ControllableUserSettingsRepository()
        val savePhotosGate = repository.enqueueGate(SettingsPreference.SAVE_PHOTOS_TO_LIBRARY)
        val autoPauseGate = repository.enqueueGate(SettingsPreference.AUTO_PAUSE)
        val viewModel = createViewModel(repository)

        viewModel.uiState.test {
            awaitItem() // loading
            awaitItem() // loaded

            viewModel.onSavePhotosToLibraryChange(true)
            viewModel.onAutoPauseChange(false)
            advanceUntilIdle()

            autoPauseGate.complete(IOException("Auto-pause failed"))
            val afterFirstFailure = awaitItem()
            assertThat(afterFirstFailure.saveError?.failedPreferences)
                .containsExactly(SettingsPreference.AUTO_PAUSE)

            savePhotosGate.complete(IOException("Photos failed"))
            val afterSecondFailure = awaitItem()
            assertThat(afterSecondFailure.saveError?.failedPreferences).containsExactly(
                SettingsPreference.AUTO_PAUSE,
                SettingsPreference.SAVE_PHOTOS_TO_LIBRARY
            )

            viewModel.onRetrySave()
            advanceUntilIdle()
            val settled = expectMostRecentItem()
            assertThat(settled.saveError).isNull()
            assertThat(settled.settings.autoPauseEnabled).isFalse()
            assertThat(settled.settings.savePhotosToLibrary).isTrue()

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun partialRetrySuccessClearsOnlySucceededPreferenceAndKeepsOtherRetryable() = runTest {
        val repository = ControllableUserSettingsRepository()
        repository.enqueueFailure(SettingsPreference.SAVE_PHOTOS_TO_LIBRARY)
        repository.enqueueFailure(SettingsPreference.AUTO_PAUSE)
        repository.enqueueFailure(SettingsPreference.AUTO_PAUSE)
        val viewModel = createViewModel(repository)

        viewModel.uiState.test {
            awaitItem() // loading
            awaitItem() // loaded

            viewModel.onSavePhotosToLibraryChange(true)
            awaitItem()
            viewModel.onAutoPauseChange(false)
            val bothFailed = awaitItem()
            val initialError = requireNotNull(bothFailed.saveError)
            assertThat(initialError.failedPreferences).containsExactly(
                SettingsPreference.SAVE_PHOTOS_TO_LIBRARY,
                SettingsPreference.AUTO_PAUSE
            )

            viewModel.onRetrySave()
            advanceUntilIdle()
            val afterPartialRetry = expectMostRecentItem()
            assertThat(afterPartialRetry.settings.savePhotosToLibrary).isTrue()
            assertThat(afterPartialRetry.settings.autoPauseEnabled).isTrue()
            val remainingError = requireNotNull(afterPartialRetry.saveError)
            assertThat(remainingError.failedPreferences)
                .containsExactly(SettingsPreference.AUTO_PAUSE)
            assertThat(remainingError.id).isGreaterThan(initialError.id)

            val historyBeforeSecondRetry = repository.writeHistory.size
            viewModel.onRetrySave()
            advanceUntilIdle()
            val afterSecondRetry = expectMostRecentItem()
            assertThat(afterSecondRetry.settings.autoPauseEnabled).isFalse()
            assertThat(afterSecondRetry.saveError).isNull()
            assertThat(repository.writeHistory.drop(historyBeforeSecondRetry))
                .containsExactly(SettingsPreference.AUTO_PAUSE)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun supersedingFailedPreferenceClearsOnlyThatPreferenceError() = runTest {
        val repository = ControllableUserSettingsRepository()
        repository.enqueueFailure(SettingsPreference.DISTANCE_UNIT)
        repository.enqueueFailure(SettingsPreference.AUTO_PAUSE)
        val viewModel = createViewModel(repository)

        viewModel.uiState.test {
            awaitItem() // loading
            awaitItem() // loaded

            viewModel.onDistanceUnitChange(DistanceUnit.IMPERIAL)
            awaitItem()
            viewModel.onAutoPauseChange(false)
            val bothFailed = awaitItem()
            assertThat(bothFailed.saveError?.failedPreferences).containsExactly(
                SettingsPreference.DISTANCE_UNIT,
                SettingsPreference.AUTO_PAUSE
            )

            viewModel.onDistanceUnitChange(DistanceUnit.METRIC)
            advanceUntilIdle()
            val afterSupersede = expectMostRecentItem()
            assertThat(afterSupersede.saveError?.failedPreferences)
                .containsExactly(SettingsPreference.AUTO_PAUSE)

            viewModel.onRetrySave()
            advanceUntilIdle()
            val settled = expectMostRecentItem()
            assertThat(settled.saveError).isNull()
            assertThat(settled.settings.distanceUnit).isEqualTo(DistanceUnit.METRIC)
            assertThat(settled.settings.autoPauseEnabled).isFalse()

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun supersedingFailedPreferenceWithAnotherFailureReplacesItsRetryTarget() = runTest {
        val repository = ControllableUserSettingsRepository()
        repository.enqueueFailure(SettingsPreference.DISTANCE_UNIT)
        repository.enqueueFailure(SettingsPreference.DISTANCE_UNIT)
        val viewModel = createViewModel(repository)

        viewModel.uiState.test {
            awaitItem() // loading
            awaitItem() // loaded

            viewModel.onDistanceUnitChange(DistanceUnit.IMPERIAL)
            val firstFailure = awaitItem()
            val firstErrorId = requireNotNull(firstFailure.saveError).id

            viewModel.onDistanceUnitChange(DistanceUnit.METRIC)
            advanceUntilIdle()
            val secondFailure = expectMostRecentItem()
            assertThat(secondFailure.saveError?.failedPreferences)
                .containsExactly(SettingsPreference.DISTANCE_UNIT)
            assertThat(requireNotNull(secondFailure.saveError).id).isGreaterThan(firstErrorId)

            viewModel.onRetrySave()
            advanceUntilIdle()
            val settled = expectMostRecentItem()
            assertThat(settled.saveError).isNull()
            assertThat(settled.settings.distanceUnit).isEqualTo(DistanceUnit.METRIC)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun staleSlowWriteCompletionDoesNotOverwriteNewerPreferenceState() = runTest {
        val repository = ControllableUserSettingsRepository()
        val slowDistanceGate = repository.enqueueGate(SettingsPreference.DISTANCE_UNIT)
        repository.enqueueFailure(SettingsPreference.DISTANCE_UNIT)
        val slowAutoPauseGate = repository.enqueueGate(SettingsPreference.AUTO_PAUSE)
        val viewModel = createViewModel(repository)

        viewModel.uiState.test {
            awaitItem() // loading
            awaitItem() // loaded

            viewModel.onDistanceUnitChange(DistanceUnit.IMPERIAL)
            advanceUntilIdle()
            viewModel.onDistanceUnitChange(DistanceUnit.METRIC)
            advanceUntilIdle()
            // The newer write waits for the slow one, so nothing has failed yet.
            assertThat(viewModel.uiState.value.saveError).isNull()

            // The slow write meets the queued failure, but it is stale, so it stays silent; the
            // newer Metric write then runs alone and lands last.
            slowDistanceGate.complete(null)
            advanceUntilIdle()
            assertThat(viewModel.uiState.value.saveError).isNull()
            assertThat(repository.currentSettings.distanceUnit).isEqualTo(DistanceUnit.METRIC)

            viewModel.onAutoPauseChange(false)
            advanceUntilIdle()
            viewModel.onAutoPauseChange(true)
            advanceUntilIdle()
            slowAutoPauseGate.complete(IOException("Stale failure"))
            advanceUntilIdle()
            assertThat(viewModel.uiState.value.saveError).isNull()
            assertThat(repository.currentSettings.autoPauseEnabled).isTrue()

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun retainedRetryNeverOverwritesNewerSelectionOfTheSamePreference() = runTest {
        val repository = ControllableUserSettingsRepository()
        repository.enqueueFailure(SettingsPreference.DISTANCE_UNIT)
        val viewModel = createViewModel(repository)

        viewModel.uiState.test {
            awaitItem() // loading
            awaitItem() // loaded

            viewModel.onDistanceUnitChange(DistanceUnit.IMPERIAL)
            advanceUntilIdle()
            viewModel.onAutoPauseChange(false)
            advanceUntilIdle()
            assertThat(viewModel.uiState.value.saveError?.failedPreferences)
                .containsExactly(SettingsPreference.DISTANCE_UNIT)

            val retryGate = repository.enqueueGate(SettingsPreference.DISTANCE_UNIT)
            viewModel.onRetrySave()
            advanceUntilIdle()
            viewModel.onDistanceUnitChange(DistanceUnit.METRIC)
            advanceUntilIdle()

            retryGate.complete(null)
            advanceUntilIdle()

            assertThat(repository.currentSettings.distanceUnit).isEqualTo(DistanceUnit.METRIC)
            assertThat(viewModel.uiState.value.saveError).isNull()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun dismissingSaveErrorClearsFailuresAndPreservesUnrelatedInFlightWrite() = runTest {
        val repository = ControllableUserSettingsRepository()
        repository.enqueueFailure(SettingsPreference.SAVE_PHOTOS_TO_LIBRARY)
        val autoPauseGate = repository.enqueueGate(SettingsPreference.AUTO_PAUSE)
        val viewModel = createViewModel(repository)

        viewModel.uiState.test {
            awaitItem() // loading
            awaitItem() // loaded

            viewModel.onSavePhotosToLibraryChange(true)
            awaitItem()

            viewModel.onAutoPauseChange(false)
            advanceUntilIdle()

            viewModel.onDismissSaveError()
            assertThat(awaitItem().saveError).isNull()

            val historyAfterDismiss = repository.writeHistory.size
            viewModel.onRetrySave()
            advanceUntilIdle()
            assertThat(repository.writeHistory).hasSize(historyAfterDismiss)

            autoPauseGate.complete(IOException("Unrelated in-flight failure"))
            val afterInFlightFailure = awaitItem()
            assertThat(afterInFlightFailure.saveError?.failedPreferences)
                .containsExactly(SettingsPreference.AUTO_PAUSE)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun dismissingErrorDuringInFlightRetryPreventsLateFailureFromReappearing() = runTest {
        val repository = ControllableUserSettingsRepository()
        repository.enqueueFailure(SettingsPreference.SAVE_PHOTOS_TO_LIBRARY)
        val viewModel = createViewModel(repository)

        viewModel.uiState.test {
            awaitItem() // loading
            awaitItem() // loaded

            viewModel.onSavePhotosToLibraryChange(true)
            awaitItem()

            val retryGate = repository.enqueueGate(SettingsPreference.SAVE_PHOTOS_TO_LIBRARY)
            viewModel.onRetrySave()
            advanceUntilIdle()

            viewModel.onDismissSaveError()
            assertThat(awaitItem().saveError).isNull()

            retryGate.complete(IOException("Retry failed after dismiss"))
            advanceUntilIdle()
            assertThat(viewModel.uiState.value.saveError).isNull()

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun repeatedRetryWhileInFlightDoesNotDuplicatePreferenceWrite() = runTest {
        val repository = ControllableUserSettingsRepository()
        repository.enqueueFailure(SettingsPreference.SAVE_PHOTOS_TO_LIBRARY)
        val viewModel = createViewModel(repository)

        viewModel.uiState.test {
            awaitItem() // loading
            awaitItem() // loaded

            viewModel.onSavePhotosToLibraryChange(true)
            awaitItem()

            val retryGate = repository.enqueueGate(SettingsPreference.SAVE_PHOTOS_TO_LIBRARY)
            viewModel.onRetrySave()
            viewModel.onRetrySave()
            advanceUntilIdle()

            assertThat(repository.writeHistory).containsExactly(
                SettingsPreference.SAVE_PHOTOS_TO_LIBRARY,
                SettingsPreference.SAVE_PHOTOS_TO_LIBRARY
            )

            retryGate.complete(null)
            advanceUntilIdle()
            val settled = expectMostRecentItem()
            assertThat(settled.saveError).isNull()
            assertThat(settled.settings.savePhotosToLibrary).isTrue()

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun fallsBackToDefaultSettingsWhenReadStreamThrowsIoException() = runTest {
        val failingRepository = FakeUserSettingsRepository(
            settingsFlowOverride = flow { throw IOException("Unreadable preferences file") }
        )
        val viewModel = createViewModel(failingRepository)

        viewModel.uiState.test {
            awaitItem() // loading
            val recovered = awaitItem()
            assertThat(recovered.isLoaded).isTrue()
            assertThat(recovered.settings).isEqualTo(UserSettings())
            assertThat(recovered.saveError).isNull()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun followsMotionSensorAccessAndRemembersItAsked() = runTest {
        val access = FakeMotionSensorAccess(granted = false)
        val settings = FakeUserSettingsRepository()
        val viewModel = SettingsViewModel(
            userSettingsRepository = settings,
            offlineCountryRepository = FakeOfflineCountryRepository(),
            hikeRepository = FakeHikeRepository(),
            libraryBackupRepository = FakeLibraryBackupRepository(),
            mapCacheRepository = FakeMapCacheRepository(),
            appBuildInfo = AppBuildInfo(versionName = "0.1.0", versionCode = 1),
            healthConnectGateway = FakeHealthConnectGateway(),
            motionSensorAccess = access,
            proEntitlementRepository = FakeProEntitlementRepository()
        )

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().motionSensors)
                .isEqualTo(MotionSensorsSetting(isSupported = true, isGranted = false))

            viewModel.onMotionAccessAsked()
            advanceUntilIdle()
            assertThat(settings.currentSettings.motionAccessAsked).isTrue()
            assertThat(settings.currentSettings.motionDisclosureAcceptedVersion)
                .isEqualTo(MotionSensorsDisclosure.CURRENT_VERSION)

            access.grant()
            viewModel.onMotionAccessAnswered()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().motionSensors.isGranted).isTrue()

            // Back from system settings, where the hiker may have changed it.
            viewModel.onResume()
            assertThat(access.refreshCount).isEqualTo(2)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun createViewModel(repository: UserSettingsRepository): SettingsViewModel = SettingsViewModel(
        userSettingsRepository = repository,
        offlineCountryRepository = FakeOfflineCountryRepository(),
        hikeRepository = FakeHikeRepository(),
        libraryBackupRepository = FakeLibraryBackupRepository(),
        mapCacheRepository = FakeMapCacheRepository(),
        appBuildInfo = AppBuildInfo(versionName = "0.1.0", versionCode = 1),
        healthConnectGateway = FakeHealthConnectGateway(),
        proEntitlementRepository = FakeProEntitlementRepository(),
        motionSensorAccess = FakeMotionSensorAccess()
    )

    @Test
    fun startsBackupAndRestoreFromPickedDocumentsAndKeepsEachOutcomeUntilDismissed() = runTest {
        val backup = FakeLibraryBackupRepository(fileName = "OpenHikes Library 2026-12-14.zip")
        val viewModel = SettingsViewModel(
            userSettingsRepository = FakeUserSettingsRepository(),
            offlineCountryRepository = FakeOfflineCountryRepository(),
            hikeRepository = FakeHikeRepository(
                listOf(Hike(id = HikeId("ridge"), title = "Ridge", distanceMeters = 1_000.0, dateEpochMillis = 0L))
            ),
            libraryBackupRepository = backup,
            mapCacheRepository = FakeMapCacheRepository(),
            appBuildInfo = AppBuildInfo(versionName = "0.1.0", versionCode = 1),
            healthConnectGateway = FakeHealthConnectGateway(),
            proEntitlementRepository = FakeProEntitlementRepository(),
            motionSensorAccess = FakeMotionSensorAccess()
        )

        assertThat(viewModel.backupFileName()).isEqualTo("OpenHikes Library 2026-12-14.zip")
        viewModel.uiState.test {
            val idle = awaitState { it.isLoaded && it.hasHikes }
            assertThat(idle.libraryBackup).isEqualTo(LibraryBackupState.Idle)

            viewModel.onBackupDestinationPicked(null)
            assertThat(backup.backupUris).isEmpty()
            viewModel.onBackupDestinationPicked("content://picked/backup.zip")
            assertThat(backup.backupUris).containsExactly("content://picked/backup.zip")
            awaitState { it.libraryBackup == LibraryBackupState.Running(LibraryBackupOperation.BACK_UP) }
            backup.report(completedHikes = 1, totalHikes = 1)
            awaitState { (it.libraryBackup as? LibraryBackupState.Running)?.fraction == 1f }
            backup.finish(LibraryBackupOutcome.BackedUp(hikeCount = 1, photoCount = 0))
            awaitState { it.libraryBackup is LibraryBackupState.Finished }

            viewModel.onDismissLibraryBackupOutcome()
            awaitState { it.libraryBackup == LibraryBackupState.Idle }
            viewModel.onRestoreSourcePicked(null)
            viewModel.onRestoreSourcePicked("content://picked/backup.zip")
            assertThat(backup.restoreUris).containsExactly("content://picked/backup.zip")
            awaitState { it.libraryBackup == LibraryBackupState.Running(LibraryBackupOperation.RESTORE) }

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun surfacesBackupTooLargeFailureInSettingsStateUntilDismissed() = runTest {
        val backup = FakeLibraryBackupRepository()
        val viewModel = SettingsViewModel(
            userSettingsRepository = FakeUserSettingsRepository(),
            offlineCountryRepository = FakeOfflineCountryRepository(),
            hikeRepository = FakeHikeRepository(
                listOf(Hike(id = HikeId("ridge"), title = "Ridge", distanceMeters = 1_000.0, dateEpochMillis = 0L))
            ),
            libraryBackupRepository = backup,
            mapCacheRepository = FakeMapCacheRepository(),
            appBuildInfo = AppBuildInfo(versionName = "0.1.0", versionCode = 1),
            healthConnectGateway = FakeHealthConnectGateway(),
            proEntitlementRepository = FakeProEntitlementRepository(),
            motionSensorAccess = FakeMotionSensorAccess()
        )

        viewModel.uiState.test {
            awaitState { it.isLoaded && it.hasHikes }
            viewModel.onBackupDestinationPicked("content://picked/backup.zip")
            awaitState { it.libraryBackup == LibraryBackupState.Running(LibraryBackupOperation.BACK_UP) }

            val failure = LibraryBackupOutcome.Failed(LibraryBackupOperation.BACK_UP, LibraryBackupFailure.TOO_LARGE)
            backup.finish(failure)
            assertThat(awaitState { it.libraryBackup is LibraryBackupState.Finished }.libraryBackup)
                .isEqualTo(LibraryBackupState.Finished(failure))

            viewModel.onDismissLibraryBackupOutcome()
            assertThat(awaitState { it.libraryBackup == LibraryBackupState.Idle }.libraryBackup)
                .isEqualTo(LibraryBackupState.Idle)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun clearIsOfferedOnlyWhileACacheHoldsEntriesNotWhileItsEmptyDatabaseTakesSpace() = runTest {
        val cache = FakeMapCacheRepository(cachedBytes = 20_480L).apply {
            bytesWithNoEntries = 8_192L
            bytesLeftAfterClear = 8_192L
        }
        val viewModel = SettingsViewModel(
            userSettingsRepository = FakeUserSettingsRepository(),
            offlineCountryRepository = FakeOfflineCountryRepository(),
            hikeRepository = FakeHikeRepository(),
            libraryBackupRepository = FakeLibraryBackupRepository(),
            mapCacheRepository = cache,
            appBuildInfo = AppBuildInfo(versionName = "0.1.0", versionCode = 1),
            healthConnectGateway = FakeHealthConnectGateway(),
            proEntitlementRepository = FakeProEntitlementRepository(),
            motionSensorAccess = FakeMotionSensorAccess()
        )

        viewModel.uiState.test {
            val measured = awaitState { it.mapCacheBytes == 20_480L }
            assertThat(measured.canClearMapCache).isTrue()

            viewModel.onClearMapCache()
            val cleared = awaitState { it.mapCacheBytes == 8_192L }
            assertThat(cleared.canClearMapCache).isFalse()

            viewModel.onClearMapCache()
            assertThat(cache.clearCalls).isEqualTo(1)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private suspend fun ReceiveTurbine<SettingsUiState>.awaitState(
        predicate: (SettingsUiState) -> Boolean
    ): SettingsUiState {
        while (true) {
            val state = awaitItem()
            if (predicate(state)) return state
        }
    }

    @Test
    fun healthConnectIsOffByDefaultAndAsksForNothingUntilTheHikerTurnsItOn() = runTest {
        val gateway = FakeHealthConnectGateway()
        val repository = FakeUserSettingsRepository()
        val viewModel = observedViewModel(repository, gateway)

        assertThat(viewModel.uiState.value.savesHikesToHealthConnect).isFalse()
        assertThat(viewModel.uiState.value.healthConnectPrompt).isNull()
        assertThat(gateway.permissionRequestCount).isEqualTo(0)

        viewModel.onSavesHikesToHealthConnectChange(true)
        advanceUntilIdle()

        val prompt = viewModel.uiState.value.healthConnectPrompt!!
        assertThat(prompt.kind).isEqualTo(HealthConnectPrompt.Kind.REQUEST_PERMISSION)
        assertThat(repository.currentSettings.savesHikesToHealthConnect).isFalse()

        viewModel.onHealthConnectPromptHandled(prompt.id)
        viewModel.onHealthConnectPermissionResult(true)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.healthConnectPrompt).isNull()
        assertThat(repository.currentSettings.savesHikesToHealthConnect).isTrue()
        assertThat(viewModel.uiState.value.savesHikesToHealthConnect).isTrue()
    }

    @Test
    fun aRefusedHealthConnectPermissionLeavesTheSwitchOffAndSaysWhy() = runTest {
        val repository = FakeUserSettingsRepository()
        val viewModel = observedViewModel(repository, FakeHealthConnectGateway())

        viewModel.onSavesHikesToHealthConnectChange(true)
        advanceUntilIdle()
        viewModel.onHealthConnectPermissionResult(false)
        advanceUntilIdle()

        assertThat(repository.currentSettings.savesHikesToHealthConnect).isFalse()
        assertThat(viewModel.uiState.value.savesHikesToHealthConnect).isFalse()
        assertThat(viewModel.uiState.value.healthConnect.wasDenied).isTrue()
    }

    @Test
    fun aHealthConnectPermissionAlreadyGrantedTurnsTheSwitchOnWithoutAsking() = runTest {
        val gateway = FakeHealthConnectGateway().apply { grantedTypes = setOf(HealthConnectDataType.EXERCISE) }
        val repository = FakeUserSettingsRepository()
        val viewModel = observedViewModel(repository, gateway)

        viewModel.onSavesHikesToHealthConnectChange(true)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.healthConnectPrompt).isNull()
        assertThat(repository.currentSettings.savesHikesToHealthConnect).isTrue()

        viewModel.onSavesHikesToHealthConnectChange(false)
        advanceUntilIdle()
        assertThat(repository.currentSettings.savesHikesToHealthConnect).isFalse()
        assertThat(viewModel.uiState.value.savesHikesToHealthConnect).isFalse()
    }

    @Test
    fun healthConnectMissingOrOutdatedIsSaidRatherThanAskedFor() = runTest {
        val gateway = FakeHealthConnectGateway().apply { currentAvailability = HealthConnectAvailability.UNAVAILABLE }
        val repository = FakeUserSettingsRepository()
        val viewModel = observedViewModel(repository, gateway)

        assertThat(viewModel.uiState.value.healthConnect.availability).isEqualTo(HealthConnectAvailability.UNAVAILABLE)
        viewModel.onSavesHikesToHealthConnectChange(true)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.healthConnectPrompt).isNull()
        assertThat(repository.currentSettings.savesHikesToHealthConnect).isFalse()

        gateway.currentAvailability = HealthConnectAvailability.NEEDS_UPDATE
        viewModel.onSavesHikesToHealthConnectChange(true)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.healthConnectPrompt?.kind)
            .isEqualTo(HealthConnectPrompt.Kind.UPDATE_PROVIDER)
        assertThat(repository.currentSettings.savesHikesToHealthConnect).isFalse()
    }

    @Test
    fun aPermissionRemovedInHealthConnectReadsAsOffWhenSettingsComesBack() = runTest {
        val gateway = FakeHealthConnectGateway().apply { grantedTypes = HealthConnectDataType.entries.toSet() }
        val repository = FakeUserSettingsRepository(UserSettings(savesHikesToHealthConnect = true))
        val viewModel = observedViewModel(repository, gateway)
        assertThat(viewModel.uiState.value.savesHikesToHealthConnect).isTrue()

        gateway.grantedTypes = emptySet()
        viewModel.onResume()
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.savesHikesToHealthConnect).isFalse()
        assertThat(viewModel.uiState.value.healthConnect.canWriteSessions).isFalse()
    }

    private fun TestScope.observedViewModel(
        repository: FakeUserSettingsRepository,
        gateway: FakeHealthConnectGateway
    ): SettingsViewModel {
        val viewModel = SettingsViewModel(
            userSettingsRepository = repository,
            offlineCountryRepository = FakeOfflineCountryRepository(),
            hikeRepository = FakeHikeRepository(),
            libraryBackupRepository = FakeLibraryBackupRepository(),
            mapCacheRepository = FakeMapCacheRepository(),
            appBuildInfo = AppBuildInfo(versionName = "0.1.0", versionCode = 1),
            healthConnectGateway = gateway,
            proEntitlementRepository = FakeProEntitlementRepository(),
            motionSensorAccess = FakeMotionSensorAccess()
        )
        backgroundScope.launch { viewModel.uiState.collect {} }
        advanceUntilIdle()
        return viewModel
    }
}
