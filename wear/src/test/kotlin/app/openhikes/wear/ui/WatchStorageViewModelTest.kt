package app.openhikes.wear.ui

import app.openhikes.core.testing.MainDispatcherRule
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchStorageViewModelTest {
    @get:Rule
    val mainDispatcher = MainDispatcherRule()

    @Test
    fun eachShowingOfTheHomeScreenLooksAtTheStorageAgain() = runTest {
        var isFull = true
        val viewModel = WatchStorageViewModel { isFull }
        assertThat(viewModel.isFull.value).isFalse()

        viewModel.onShown()
        runCurrent()
        assertThat(viewModel.isFull.value).isTrue()

        isFull = false
        viewModel.onShown()
        runCurrent()
        assertThat(viewModel.isFull.value).isFalse()
    }
}
