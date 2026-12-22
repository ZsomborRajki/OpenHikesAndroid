package app.openhikes.core.data

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.PostedWeatherWarning
import app.openhikes.core.model.WeatherAlertOrigin
import app.openhikes.core.testing.WeatherTestFixtures
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class FileWeatherReadingStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun TestScope.store() = FileWeatherReadingStore(
        file = File(folder.root, FileWeatherReadingStore.FILE_NAME),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
        ioDispatcher = UnconfinedTestDispatcher(testScheduler)
    )

    private fun posted(id: String, isRead: Boolean) = PostedWeatherWarning(
        warning = OpenedWeatherWarning(
            alert = WeatherTestFixtures.severeAlert(id, endsAtEpochMillis = 1_750_003_600_000L),
            origin = WeatherAlertOrigin(WeatherTestFixtures.THUMSEE_COORDINATE, 1_750_000_000_000L),
            placeName = "Flatirons"
        ),
        isRead = isRead
    )

    @Test
    fun keepsOnePostedWarningAndLeavesNothingOfItBehind() = runTest {
        assertThat(store().loadWarning()).isNull()

        store().saveWarning(posted("storm-1", isRead = false))
        store().saveWarning(posted("storm-2", isRead = true))

        assertThat(store().loadWarning()).isEqualTo(posted("storm-2", isRead = true))
        assertThat(folder.root.list()).hasLength(1)
        assertThat(store().load()).isNull()

        store().saveWarning(null)
        assertThat(store().loadWarning()).isNull()
        assertThat(folder.root.list()).isEmpty()
    }

    @Test
    fun aFileThatCannotBeReadIsNoWarning() = runTest {
        store().saveWarning(posted("storm-1", isRead = false))
        folder.root.listFiles().orEmpty().single().writeText("{\"warning\":")

        assertThat(store().loadWarning()).isNull()
    }
}
