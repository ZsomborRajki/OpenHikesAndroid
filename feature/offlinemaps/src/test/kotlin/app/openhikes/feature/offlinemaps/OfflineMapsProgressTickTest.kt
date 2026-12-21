package app.openhikes.feature.offlinemaps

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.ViewModelStore
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.offline.OfflineCountryManifestParser
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.model.OfflineCountriesState
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryDownload
import app.openhikes.core.model.OfflineDownloadPhase
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.OfflineListPhase
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.TestScope
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a download getting further, which it reports twice a second, runs on the Offline Maps screen. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-rUS-w400dp-h1600dp")
class OfflineMapsProgressTickTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val seededCountries = OfflineCountryManifestParser
        .parseCatalog(TestFixtures.offlineCountriesSeedJson())
        .readableCountries
    private val austria = seededCountries.first { it.id == "AT" }
    private val slovenia = seededCountries.first { it.id == "SI" }
    private val repository = FakeOfflineCountryRepository(
        OfflineCountriesState(
            isPrepared = true,
            listPhase = OfflineListPhase.LOADED,
            offered = seededCountries,
            downloads = mapOf("AT" to download(austria, attemptId = 1L), "SI" to download(slovenia, attemptId = 2L))
        )
    )

    private var runs: ComposableRunWatch? = null
    private val viewModelStore = ViewModelStore()

    @After
    fun tearDown() {
        runs?.close()
        viewModelStore.clear()
    }

    @Test
    fun aTickRunsTheRowOfItsOwnCountryAlone() {
        val viewModel = showScreen()
        action("AT").assertIsDisplayed().assert(hasProgress(0))
        action("SI").assertIsDisplayed().assert(hasProgress(0))
        val stateBefore = viewModel.uiState.value

        val watch = ComposableRunWatch.open(APP_PACKAGE).also { runs = it }
        report(austria, percent = 25)
        report(austria, percent = 50)
        watch.close()

        action("AT").assert(hasProgress(50))
        action("SI").assert(hasProgress(0))
        val names = watch.runs.map { it.substringBefore(" (").removePrefix(FEATURE_PACKAGE).substringBefore('.') }
        assertWithMessage("rows that ran in two ticks").that(names.count { it == "BindCountryRow" }).isEqualTo(2)
        assertWithMessage("parts of the screen that are no country's row")
            .that(names.filter { it.startsWith("OfflineMaps") || it.startsWith("OfflineCountries") || "add" in it })
            .isEmpty()
        assertThat(viewModel.uiState.value).isSameInstanceAs(stateBefore)
    }

    @Test
    fun aNewPhaseShowsTheBytesItCameWithAndTheOtherDownloadKeepsItsOwn() {
        val viewModel = showScreen()
        report(austria, percent = 40)
        report(slovenia, percent = 20)
        val before = viewModel.uiState.value
        val austriaBytes = before.downloadWrittenBytes.getValue("AT")
        val sloveniaBytes = before.downloadWrittenBytes.getValue("SI")
        val writtenBefore = austriaBytes.value

        report(austria, percent = 60, phase = OfflineDownloadPhase.PAUSED_CONSERVING)

        assertThat(austriaBytes.value).isEqualTo(writtenBefore)
        assertThat(viewModel.uiState.value.downloadWrittenBytes.getValue("SI")).isSameInstanceAs(sloveniaBytes)
        action("AT").assert(hasProgress(60))
        action("SI").assert(hasProgress(20))
    }

    @Test
    fun aDownloadThatEndedKeepsItsLastProgressSoItsRowNeverStepsBack() {
        val viewModel = showScreen()
        report(austria, percent = 40)
        val bytes = viewModel.uiState.value.downloadWrittenBytes.getValue("AT")
        val written = bytes.value

        repository.setState(repository.state.value.let { it.copy(downloads = it.downloads - "AT") })
        composeRule.waitForIdle()

        assertThat(viewModel.uiState.value.downloads.keys).containsExactly("SI")
        assertThat(viewModel.uiState.value.downloadWrittenBytes.keys).containsExactly("SI")
        assertThat(bytes.value).isEqualTo(written)
    }

    @Test
    fun aReplacementAttemptLeavesTheOldRowsProgressIntactUntilItIsReplaced() {
        val viewModel = showScreen()
        report(austria, percent = 40)
        val oldBytes = viewModel.uiState.value.downloadWrittenBytes.getValue("AT")
        val written = oldBytes.value
        val state = repository.state.value

        repository.setState(state.copy(downloads = state.downloads + ("AT" to download(austria, attemptId = 3L))))
        composeRule.waitForIdle()

        action("AT").assert(hasProgress(0))
        report(austria, percent = 10)
        action("AT").assert(hasProgress(10))
        assertThat(oldBytes.value).isEqualTo(written)
    }

    private fun showScreen(): OfflineMapsViewModel {
        val viewModel = OfflineMapsViewModel(
            overMap = true,
            offlineCountryRepository = repository,
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            mapClaimCoordinator = MapClaimCoordinator(),
            locationFeed = FakeLocationFeed(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            defaultDispatcher = Dispatchers.Main,
            applicationScope = TestScope()
        )
        viewModelStore.put("offline", viewModel)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                OfflineMapsRoute(overMap = true, onBack = {}, viewModel = viewModel)
            }
        }
        composeRule.waitForIdle()
        return viewModel
    }

    private fun report(
        country: OfflineCountry,
        percent: Int,
        phase: OfflineDownloadPhase = OfflineDownloadPhase.DOWNLOADING
    ) {
        val state = repository.state.value
        val current = state.downloads.getValue(country.id)
        val next = current.copy(phase = phase, writtenBytes = current.totalBytes * percent / 100)
        repository.setState(state.copy(downloads = state.downloads + (country.id to next)))
        composeRule.waitForIdle()
    }

    private fun action(countryId: String) = composeRule.onNodeWithTag(OpenHikesTestTags.offlineCountryAction(countryId))

    private fun hasProgress(percent: Int) = SemanticsMatcher("download reports $percent%") { node ->
        node.config.getOrNull(SemanticsProperties.StateDescription)?.startsWith("$percent%") == true
    }

    private fun download(country: OfflineCountry, attemptId: Long) = OfflineCountryDownload(
        country = country,
        roles = listOf(OfflineFileRole.BASEMAP),
        phase = OfflineDownloadPhase.DOWNLOADING,
        attemptId = attemptId
    )

    private companion object {
        const val APP_PACKAGE = "app.openhikes."
        const val FEATURE_PACKAGE = "app.openhikes.feature.offlinemaps."
    }
}
