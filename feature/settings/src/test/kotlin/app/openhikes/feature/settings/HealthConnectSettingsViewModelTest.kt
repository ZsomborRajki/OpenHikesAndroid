package app.openhikes.feature.settings

import app.openhikes.core.model.HealthConnectAvailability
import app.openhikes.core.model.HealthConnectDataType
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHealthConnectGateway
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
class HealthConnectSettingsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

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
    fun grantingHealthConnectAccessOutsideTheAppClearsTheRefusalButDoesNotEnableExport() = runTest {
        val gateway = FakeHealthConnectGateway()
        val repository = FakeUserSettingsRepository()
        val viewModel = observedViewModel(repository, gateway)
        viewModel.onSavesHikesToHealthConnectChange(true)
        advanceUntilIdle()
        viewModel.onHealthConnectPromptHandled(viewModel.uiState.value.healthConnectPrompt!!.id)
        viewModel.onHealthConnectPermissionResult(false)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.healthConnectSummary)
            .isEqualTo(R.string.settings_health_connect_denied_summary)

        gateway.grantedTypes = setOf(HealthConnectDataType.EXERCISE)
        viewModel.onResume(SettingsCategory.HEALTH_PHOTOS)
        advanceUntilIdle()

        val resumed = viewModel.uiState.value
        assertThat(resumed.healthConnect.wasDenied).isFalse()
        assertThat(resumed.healthConnectSummary).isEqualTo(R.string.settings_health_connect_summary)
        assertThat(resumed.savesHikesToHealthConnect).isFalse()
        assertThat(repository.currentSettings.savesHikesToHealthConnect).isFalse()

        viewModel.onSavesHikesToHealthConnectChange(true)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.healthConnectPrompt).isNull()
        assertThat(viewModel.uiState.value.savesHikesToHealthConnect).isTrue()
        assertThat(viewModel.uiState.value.healthConnectSummary).isEqualTo(R.string.settings_health_connect_summary)
    }

    @Test
    fun enablingHealthConnectClearsARefusalEvenBeforeTheNextResumeCheck() = runTest {
        val gateway = FakeHealthConnectGateway()
        val viewModel = observedViewModel(FakeUserSettingsRepository(), gateway)
        viewModel.onHealthConnectPermissionResult(false)
        advanceUntilIdle()

        gateway.grantedTypes = setOf(HealthConnectDataType.EXERCISE)
        viewModel.onSavesHikesToHealthConnectChange(true)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.savesHikesToHealthConnect).isTrue()
        assertThat(viewModel.uiState.value.healthConnectSummary).isEqualTo(R.string.settings_health_connect_summary)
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
        viewModel.onResume(SettingsCategory.HEALTH_PHOTOS)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.savesHikesToHealthConnect).isFalse()
        assertThat(viewModel.uiState.value.healthConnect.canWriteSessions).isFalse()
        assertThat(viewModel.uiState.value.healthConnectSummary)
            .isEqualTo(R.string.settings_health_connect_denied_summary)
    }

    private fun TestScope.observedViewModel(
        repository: FakeUserSettingsRepository,
        gateway: FakeHealthConnectGateway
    ): SettingsViewModel {
        val viewModel = createTestSettingsViewModel(
            repository = repository,
            healthConnectGateway = gateway
        )
        viewModel.onResume(SettingsCategory.HEALTH_PHOTOS)
        backgroundScope.launch { viewModel.uiState.collect {} }
        advanceUntilIdle()
        return viewModel
    }
}
