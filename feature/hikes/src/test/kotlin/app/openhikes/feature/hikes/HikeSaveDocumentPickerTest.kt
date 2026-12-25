package app.openhikes.feature.hikes

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeExportFormat
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.FakeTrailPointSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.EnglishPhotoPinWords
import app.openhikes.core.testing.android.FakeHikeCommonsPhotoSearch
import app.openhikes.core.testing.android.FakeHikeLinkRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeKeptTileStore
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWatchTrailSender
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class HikeSaveDocumentPickerTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun confirmedLargeGpxSurvivesProcessRecreationAndConsumesOnlyItsResult() = runTest {
        repo.gpxExportsExceedImportLimits = true
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val original = viewModel(activity.get())
        val registry = PickerRegistry()
        original.onShareAction(HikeShareAction.SaveToFiles(HikeExportFormat.GPX))
        original.onShareAction(HikeShareAction.SaveToFiles(HikeExportFormat.GPX))
        advanceUntilIdle()
        assertThat(original.saveRequest.value).isNull()
        assertThat(repo.preparedGpxSaveCalls).isEqualTo(1)
        original.onGpxLimitPromptChoice(confirmed = true)
        val request = checkNotNull(original.saveRequest.value)
        val launcher = registry.registerHikeSave(request, original)
        val launched = registry.launches.single()
        assertThat(launched.intent.type).isEqualTo(HikeExportFormat.GPX.mimeType)
        assertThat(launched.intent.getStringExtra(Intent.EXTRA_TITLE)).startsWith("Spring Ridge-")
        assertThat(repo.preparedGpxSaveCalls).isEqualTo(1)

        repo.renameHike(hike.id, "Changed Ridge").getOrThrow()
        val savedActivity = Bundle().also { activity.saveInstanceState(it) }
        val savedRegistry = Bundle().also(registry::onSaveInstanceState)
        launcher.unregister()
        activity.pause().stop().destroy()

        val restoredActivity = Robolectric.buildActivity(ComponentActivity::class.java).setup(savedActivity)
        val restored = viewModel(restoredActivity.get())
        assertThat(restored).isNotSameInstanceAs(original)
        assertThat(restored.saveRequest.value?.waitingForResult).isTrue()
        assertThat(viewModel(restoredActivity.get(), HikeId("other")).saveRequest.value).isNull()
        val restoredRegistry = PickerRegistry().apply { onRestoreInstanceState(savedRegistry) }
        restoredRegistry.deliver(launched.code, "content://files/original.gpx")
        val registration = restoredRegistry.registerHikeSave(checkNotNull(restored.saveRequest.value), restored)
        advanceUntilIdle()

        assertThat(restoredRegistry.launches).isEmpty()
        assertThat(restored.saveRequest.value).isNull()
        assertThat(repo.gpxSaveWrites).isEqualTo(1)
        assertThat(repo.lastExportedUri?.second).contains("Spring Ridge")
        assertThat(repo.lastExportedUri?.second).doesNotContain("Changed Ridge")
        registration.unregister()

        repo.gpxExportsExceedImportLimits = false
        restored.onShareAction(HikeShareAction.SaveToFiles(HikeExportFormat.GPX))
        advanceUntilIdle()
        val retry = restoredRegistry.registerHikeSave(checkNotNull(restored.saveRequest.value), restored)
        restoredRegistry.deliver(launched.code, "content://files/duplicate.gpx")
        val retryLaunch = restoredRegistry.launches.single()
        restoredRegistry.deliver(retryLaunch.code, null)
        advanceUntilIdle()

        assertThat(restored.saveRequest.value).isNull()
        assertThat(repo.gpxSaveWrites).isEqualTo(1)
        assertThat(repo.preparedGpxSaves).isEmpty()
        retry.unregister()
        restoredActivity.pause().stop().destroy()
    }

    @Test
    fun cancelAndProcessRecreationBeforeConsentCannotOpenThePicker() = runTest {
        repo.gpxExportsExceedImportLimits = true
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val original = viewModel(activity.get())
        val save = HikeShareAction.SaveToFiles(HikeExportFormat.GPX)
        val observer = backgroundScope.launch { original.uiState.collect {} }
        original.onShareAction(save)
        advanceUntilIdle()
        assertThat(original.uiState.value.gpxLimitPrompt).isEqualTo(HikeGpxLimitPrompt.SAVE)
        assertThat(original.saveRequest.value).isNull()

        original.onGpxLimitPromptChoice(confirmed = false)
        advanceUntilIdle()
        assertThat(original.saveRequest.value).isNull()
        assertThat(repo.preparedGpxSaves).isEmpty()

        original.onShareAction(save)
        advanceUntilIdle()
        assertThat(original.uiState.value.gpxLimitPrompt).isEqualTo(HikeGpxLimitPrompt.SAVE)
        val saved = Bundle().also { activity.saveInstanceState(it) }
        observer.cancel()
        activity.pause().stop().destroy()
        advanceUntilIdle()
        assertThat(repo.preparedGpxSaves).isEmpty()

        val restored = Robolectric.buildActivity(ComponentActivity::class.java).setup(saved)
        assertThat(viewModel(restored.get()).saveRequest.value).isNull()
        assertThat(repo.gpxSaveWrites).isEqualTo(0)
        restored.pause().stop().destroy()
    }

    @Test
    fun retainedViewModelDoesNotRelaunchEitherPickerAndZipWritesOnce() = runTest {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val retained = viewModel(activity.get())
        for (format in HikeExportFormat.entries) {
            val beforeRotation = PickerRegistry()
            retained.onShareAction(HikeShareAction.SaveToFiles(format))
            advanceUntilIdle()
            val oldLauncher = beforeRotation.registerHikeSave(checkNotNull(retained.saveRequest.value), retained)
            val launched = beforeRotation.launches.single()
            assertThat(launched.intent.type).isEqualTo(format.mimeType)
            val savedRegistry = Bundle().also(beforeRotation::onSaveInstanceState)
            oldLauncher.unregister()

            val afterRotation = PickerRegistry().apply { onRestoreInstanceState(savedRegistry) }
            val newLauncher = afterRotation.registerHikeSave(checkNotNull(retained.saveRequest.value), retained)
            assertThat(afterRotation.launches).isEmpty()
            val destination = if (format == HikeExportFormat.PHOTO_ARCHIVE) "content://files/archive.zip" else null
            afterRotation.deliver(launched.code, destination)
            afterRotation.deliver(launched.code, destination)
            advanceUntilIdle()
            assertThat(retained.saveRequest.value).isNull()
            newLauncher.unregister()
        }
        assertThat(repo.preparedGpxSaves).isEmpty()
        assertThat(repo.gpxSaveWrites).isEqualTo(0)
        assertThat(repo.exportHikeArchiveToUriCalls).isEqualTo(1)
        activity.pause().stop().destroy()
    }

    @Test
    fun freshViewModelWithZipOpenExplainsExpiryAndRequestsEmptyFileCleanupOnce() = runTest {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val original = viewModel(activity.get())
        original.onShareAction(HikeShareAction.SaveToFiles(HikeExportFormat.PHOTO_ARCHIVE))
        advanceUntilIdle()
        val registry = PickerRegistry()
        val launcher = registry.registerHikeSave(checkNotNull(original.saveRequest.value), original)
        val launched = registry.launches.single()
        val savedRegistry = Bundle().also(registry::onSaveInstanceState)
        val savedActivity = Bundle().also { activity.saveInstanceState(it) }
        launcher.unregister()
        activity.pause().stop().destroy()

        val restoredActivity = Robolectric.buildActivity(ComponentActivity::class.java).setup(savedActivity)
        val restored = viewModel(restoredActivity.get())
        assertThat(restored).isNotSameInstanceAs(original)
        val restoredRegistry = PickerRegistry().apply { onRestoreInstanceState(savedRegistry) }
        val registration = restoredRegistry.registerHikeSave(checkNotNull(restored.saveRequest.value), restored)
        val uri = "content://files/archive.zip"
        val observer = backgroundScope.launch { restored.uiState.collect {} }
        restoredRegistry.deliver(launched.code, uri)
        restoredRegistry.deliver(launched.code, uri)
        advanceUntilIdle()

        assertThat(restoredRegistry.launches).isEmpty()
        assertThat(restored.saveRequest.value).isNull()
        assertThat(repo.emptyExportDocumentCleanupRequests).containsExactly(uri)
        assertThat(repo.exportHikeArchiveToUriCalls).isEqualTo(0)
        assertThat(restored.uiState.value.actionError).isEqualTo(HikeDetailError.EXPORT_EXPIRED)
        assertThat(restored.uiState.value.exportSuccess).isFalse()
        registration.unregister()
        observer.cancel()
        restoredActivity.pause().stop().destroy()
    }

    @Test
    fun aPickerThatDoesNotOpenEndsTheSaveAndTheNextOneStartsAfresh() = runTest {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val viewModel = viewModel(activity.get())
        backgroundScope.launch { viewModel.uiState.collect {} }
        val registry = PickerRegistry()
        for (refusal in listOf(ActivityNotFoundException("No picker"), SecurityException("Not exported"))) {
            registry.refusal = refusal
            viewModel.onShareAction(HikeShareAction.SaveToFiles(HikeExportFormat.GPX))
            advanceUntilIdle()
            val launcher = registry.registerHikeSave(checkNotNull(viewModel.saveRequest.value), viewModel)
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.actionError).isEqualTo(HikeDetailError.EXPORT_FAILED)
            assertThat(viewModel.saveRequest.value).isNull()
            assertThat(repo.preparedGpxSaves).isEmpty()
            launcher.unregister()
        }

        registry.refusal = null
        viewModel.onShareAction(HikeShareAction.SaveToFiles(HikeExportFormat.GPX))
        advanceUntilIdle()
        val launcher = registry.registerHikeSave(checkNotNull(viewModel.saveRequest.value), viewModel)
        registry.deliver(registry.launches.single().code, "content://files/retry.gpx")
        advanceUntilIdle()
        assertThat(repo.gpxSaveWrites).isEqualTo(1)
        launcher.unregister()
        activity.pause().stop().destroy()
    }

    private fun TestScope.viewModel(activity: ComponentActivity, hikeId: HikeId = hike.id): HikeDetailViewModel {
        val factory = viewModelFactory {
            initializer {
                HikeDetailViewModel(
                    rawHikeId = hikeId.value,
                    hikeRepository = repo,
                    userSettingsRepository = FakeUserSettingsRepository(),
                    offlineCountryRepository = FakeOfflineCountryRepository(),
                    trailWalkController = FakeTrailWalkController(autoFollowStore = repo),
                    recordingController = FakeRecordingController(),
                    mapClaimCoordinator = MapClaimCoordinator(),
                    routeHighlightState = RouteHighlightState(),
                    trailPlacesOverlayState = TrailPlacesOverlayState(),
                    trailPhotosOverlayState = TrailPhotosOverlayState(),
                    photoCaptureController = PhotoCaptureController(),
                    addPlaceRequestRelay = AddPlaceRequestRelay(),
                    trailPointSource = FakeTrailPointSource(),
                    trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
                    routeElevationSource = FakeRouteElevationSource(isAvailable = false),
                    hikeCommonsPhotoSearch = FakeHikeCommonsPhotoSearch(isAvailable = false),
                    launchConfigHolder = LaunchConfigHolder(LaunchConfig()),
                    defaultDispatcher = mainDispatcherRule.testDispatcher,
                    applicationScope = this@viewModel,
                    hikeLinks = FakeHikeLinkRepository(),
                    watchTrailSender = FakeWatchTrailSender(),
                    photoPinWords = EnglishPhotoPinWords,
                    appReviewPrompt = FakeAppReviewPrompt(),
                    keptTileStore = FakeKeptTileStore(),
                    savedState = createSavedStateHandle()
                )
            }
        }
        return ViewModelProvider(activity, factory)[hikeId.value, HikeDetailViewModel::class]
    }

    private class PickerRegistry : ActivityResultRegistry() {
        data class Launch(val code: Int, val intent: Intent)

        val launches = mutableListOf<Launch>()
        var refusal: RuntimeException? = null

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?
        ) {
            refusal?.let { throw it }
            launches += Launch(requestCode, contract.createIntent(ApplicationProvider.getApplicationContext(), input))
        }

        fun deliver(requestCode: Int, uri: String?) {
            val result = if (uri == null) Activity.RESULT_CANCELED else Activity.RESULT_OK
            dispatchResult(requestCode, result, uri?.let { Intent().setData(Uri.parse(it)) })
        }
    }

    private val hikeId = HikeId("ridge")
    private val hike = Hike(
        id = hikeId,
        title = "Spring Ridge",
        dateEpochMillis = 20_000L,
        distanceMeters = 200.0,
        route = listOf(RouteCoordinate(47.718, 12.830), RouteCoordinate(47.719, 12.831)),
        photos = listOf(HikePhoto(id = "photo", hikeId = hikeId, capturedAtEpochMillis = 20_000L))
    )
    private val repo = FakeHikeRepository(listOf(hike)).apply {
        putPhotoBytesForTest("photo", byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()))
    }
}

private fun ActivityResultRegistry.registerHikeSave(
    request: HikeSaveRequest,
    viewModel: HikeDetailViewModel
): ActivityResultLauncher<String> = registerHikeSave(
    request = request,
    claimLaunch = viewModel::claimSaveDocumentLaunch,
    onResult = viewModel::onSaveDocumentResult,
    onLaunchFailed = viewModel::onSaveDocumentLaunchFailed
)
