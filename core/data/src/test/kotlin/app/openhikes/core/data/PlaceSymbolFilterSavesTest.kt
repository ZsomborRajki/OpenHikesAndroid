package app.openhikes.core.data

import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeListSort
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPointQuery
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WalkShareLayout
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaceSymbolFilterSavesTest {
    private fun TestScope.createSaves(repo: ScriptedSettingsRepository): PlaceSymbolFilterSaves =
        PlaceSymbolFilterSaves(CoroutineScope(StandardTestDispatcher(testScheduler)), repo)

    @Test
    fun failedWriteRevertsShownSymbolAndRetrySavesAndClearsError() = runTest {
        val repo = ScriptedSettingsRepository()
        val saves = createSaves(repo)
        val initialShown = repo.currentSettings.shownSearchPlaceSymbols
        saves.onStored(initialShown)

        repo.nextFailure = IOException("disk full")
        saves.toggle(TrailPlaceSymbol.SUMMIT, visible = false)
        advanceUntilIdle()

        assertThat(saves.failedSymbols.first()).containsExactly(TrailPlaceSymbol.SUMMIT)
        assertThat(saves.resolveShownSymbols(repo.currentSettings.shownSearchPlaceSymbols, saves.shownValues.first()))
            .contains(TrailPlaceSymbol.SUMMIT)

        saves.retryFailed()
        advanceUntilIdle()

        assertThat(saves.failedSymbols.first()).isEmpty()
        assertThat(repo.currentSettings.shownSearchPlaceSymbols).doesNotContain(TrailPlaceSymbol.SUMMIT)
    }

    @Test
    fun catchesStorageRuntimeExceptionAndDismissClearsFailure() = runTest {
        val repo = ScriptedSettingsRepository()
        val saves = createSaves(repo)
        saves.onStored(repo.currentSettings.shownSearchPlaceSymbols)

        repo.nextFailure = IllegalStateException("datastore write refused")
        saves.toggle(TrailPlaceSymbol.WATER, visible = false)
        advanceUntilIdle()

        assertThat(saves.failedSymbols.first()).containsExactly(TrailPlaceSymbol.WATER)

        saves.dismissFailures()
        advanceUntilIdle()

        assertThat(saves.failedSymbols.first()).isEmpty()
        assertThat(repo.currentSettings.shownSearchPlaceSymbols).contains(TrailPlaceSymbol.WATER)
    }

    @Test
    fun cancellationExceptionIsRethrownNotReportedAsSaveFailure() = runTest {
        val repo = ScriptedSettingsRepository()
        val gate = CompletableDeferred<Unit>()
        repo.gate = gate
        val saves = createSaves(repo)
        saves.onStored(repo.currentSettings.shownSearchPlaceSymbols)

        saves.toggle(TrailPlaceSymbol.SHELTER, visible = false)
        advanceUntilIdle()

        gate.completeExceptionally(CancellationException("scope closed"))
        advanceUntilIdle()

        assertThat(saves.failedSymbols.first()).isEmpty()
        assertThat(saves.resolveShownSymbols(repo.currentSettings.shownSearchPlaceSymbols, saves.shownValues.first()))
            .contains(TrailPlaceSymbol.SHELTER)
        assertThat(repo.currentSettings.shownSearchPlaceSymbols).contains(TrailPlaceSymbol.SHELTER)
    }

    @Test
    fun lateReportOfAnOlderSaveKeepsTheNewerFailure() = runTest {
        val repo = ScriptedSettingsRepository()
        val saves = createSaves(repo)
        saves.onStored(repo.currentSettings.shownSearchPlaceSymbols)

        saves.toggle(TrailPlaceSymbol.SUMMIT, visible = false)
        advanceUntilIdle()
        val storedOff = repo.currentSettings.shownSearchPlaceSymbols
        repo.nextFailure = IOException("disk full")
        saves.toggle(TrailPlaceSymbol.SUMMIT, visible = true)
        advanceUntilIdle()

        // Settings report the earlier successful "off" only after the newer "on" failed.
        saves.onStored(storedOff)
        advanceUntilIdle()

        assertThat(saves.failedSymbols.first()).containsExactly(TrailPlaceSymbol.SUMMIT)
        assertThat(saves.resolveShownSymbols(storedOff, saves.shownValues.first()))
            .doesNotContain(TrailPlaceSymbol.SUMMIT)

        saves.retryFailed()
        advanceUntilIdle()
        saves.onStored(repo.currentSettings.shownSearchPlaceSymbols)

        assertThat(saves.failedSymbols.first()).isEmpty()
        assertThat(repo.currentSettings.shownSearchPlaceSymbols).contains(TrailPlaceSymbol.SUMMIT)
    }

    @Test
    fun rapidToggleDropsStaleFailureWhenNewerWriteSucceeds() = runTest {
        val repo = ScriptedSettingsRepository()
        val firstGate = CompletableDeferred<Unit>()
        repo.gate = firstGate
        val saves = createSaves(repo)
        saves.onStored(repo.currentSettings.shownSearchPlaceSymbols)

        // First toggle starts and blocks on disk.
        saves.toggle(TrailPlaceSymbol.SUMMIT, visible = false)
        advanceUntilIdle()

        // While the first write is in flight, the hiker flips back to visible = true.
        saves.toggle(TrailPlaceSymbol.SUMMIT, visible = true)

        // First write fails with IOException; the newer write takes over and succeeds.
        repo.gate = null
        firstGate.completeExceptionally(IOException("transient io error"))
        advanceUntilIdle()

        assertThat(saves.failedSymbols.first()).isEmpty()
        assertThat(repo.currentSettings.shownSearchPlaceSymbols).contains(TrailPlaceSymbol.SUMMIT)
    }

    @Test
    fun externalStoredChangeClearsFailureForThatSymbolOnly() = runTest {
        val repo = ScriptedSettingsRepository()
        val saves = createSaves(repo)
        saves.onStored(repo.currentSettings.shownSearchPlaceSymbols)

        repo.nextFailure = IOException("disk full")
        saves.toggle(TrailPlaceSymbol.SUMMIT, visible = false)
        advanceUntilIdle()
        repo.nextFailure = IOException("disk full")
        saves.toggle(TrailPlaceSymbol.WATER, visible = false)
        advanceUntilIdle()

        assertThat(saves.failedSymbols.first()).containsExactly(TrailPlaceSymbol.SUMMIT, TrailPlaceSymbol.WATER)

        // External change updates SUMMIT in settings.
        val updated = TrailPointQuery.searchableSymbols.toSet() - TrailPlaceSymbol.SUMMIT
        saves.onStored(updated)
        advanceUntilIdle()

        assertThat(saves.failedSymbols.first()).containsExactly(TrailPlaceSymbol.WATER)
    }

    @Suppress("TooManyFunctions")
    private class ScriptedSettingsRepository : UserSettingsRepository {
        private val state = MutableStateFlow(UserSettings())
        override val userSettings: Flow<UserSettings> = state.asStateFlow()
        val currentSettings: UserSettings
            get() = state.value

        var nextFailure: Throwable? = null
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun setPlaceSymbolVisible(symbol: TrailPlaceSymbol, visible: Boolean) {
            gate?.await()
            nextFailure?.let {
                nextFailure = null
                throw it
            }
            state.update { current ->
                val nextHidden = if (visible) {
                    current.hiddenPlaceSymbols - symbol
                } else {
                    current.hiddenPlaceSymbols + symbol
                }
                current.copy(hiddenPlaceSymbols = nextHidden)
            }
        }

        override suspend fun setDistanceUnit(unit: DistanceUnit) = Unit
        override suspend fun setShowsHikingRoutes(enabled: Boolean) = Unit
        override suspend fun setAutoPauseEnabled(enabled: Boolean) = Unit
        override suspend fun setHikeRemindersEnabled(enabled: Boolean) = Unit
        override suspend fun setLiveUpdatesEnabled(enabled: Boolean) = Unit
        override suspend fun setKeepScreenAwake(enabled: Boolean) = Unit
        override suspend fun setAutoSaveTilesEnabled(enabled: Boolean) = Unit
        override suspend fun setSavePhotosToLibrary(enabled: Boolean) = Unit
        override suspend fun setSavesHikesToHealthConnect(enabled: Boolean) = Unit
        override suspend fun setBackgroundTrailTrackingEnabled(enabled: Boolean) = Unit
        override suspend fun setCommonsPhotosEnabled(enabled: Boolean) = Unit
        override suspend fun setMapStyleId(styleId: String) = Unit
        override suspend fun setOfflineCountriesExtraDetail(enabled: Boolean) = Unit
        override suspend fun setOfflineCountriesElevationData(enabled: Boolean) = Unit
        override suspend fun setJunctionWarningsEnabled(enabled: Boolean) = Unit
        override suspend fun setShowsPlacePins(enabled: Boolean) = Unit
        override suspend fun setTrailPhotosShown(shown: Boolean) = Unit
        override suspend fun setMotionAccessAsked(asked: Boolean) = Unit
        override suspend fun setMotionDisclosureAccepted(version: Int) = Unit
        override suspend fun setNotificationsDeclined(declined: Boolean) = Unit
        override suspend fun setHikeListSort(sort: HikeListSort) = Unit
        override suspend fun setRouteColoring(coloring: RouteColoring) = Unit
        override suspend fun setWalkShareLayout(layout: WalkShareLayout) = Unit
    }
}
