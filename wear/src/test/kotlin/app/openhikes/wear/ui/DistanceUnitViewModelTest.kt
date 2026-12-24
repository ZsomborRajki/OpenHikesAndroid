package app.openhikes.wear.ui

import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.wear.record.FakeWatchDistanceUnitSource
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DistanceUnitViewModelTest {
    @get:Rule
    val mainDispatcher = MainDispatcherRule()

    @Test
    fun theScreensUnitFollowsThePhonesWhileOneShows() = runTest {
        val units = FakeWatchDistanceUnitSource(DistanceUnit.METRIC)
        val viewModel = DistanceUnitViewModel(units)
        val shown = mutableListOf<DistanceUnit>()
        backgroundScope.launch { viewModel.distanceUnit.collect { shown += it } }
        runCurrent()

        units.unit.value = DistanceUnit.IMPERIAL
        runCurrent()

        assertThat(shown).containsExactly(DistanceUnit.METRIC, DistanceUnit.IMPERIAL).inOrder()
    }
}
