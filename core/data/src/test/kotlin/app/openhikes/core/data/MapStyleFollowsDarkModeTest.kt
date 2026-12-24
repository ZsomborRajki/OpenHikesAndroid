package app.openhikes.core.data

import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import app.cash.turbine.test
import app.openhikes.core.datastore.OpenHikesPreferencesDataSource
import app.openhikes.core.datastore.UserPreferences
import app.openhikes.core.datastore.UserPreferencesSerializer
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The map style the settings give, as the phone's dark mode changes between and during launches. */
@OptIn(ExperimentalCoroutinesApi::class)
class MapStyleFollowsDarkModeTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private var isPhoneDark = false
    private var refusesWrites = false
    private val darkModeAtLaunch by lazy { DarkModeAtLaunch { isPhoneDark } }

    @Test
    fun withNoPickEachLaunchOpensTheMapOfThePhonesTheme() = runTest {
        isPhoneDark = true
        val settings = settingsRepository()
        assertThat(settings.mapStyleId()).isEqualTo(MapStyleId.OPENHIKES_DARK)

        isPhoneDark = false
        assertThat(settings.mapStyleId()).isEqualTo(MapStyleId.OPENHIKES_DARK)

        darkModeAtLaunch.onAppOpened()
        assertThat(settings.mapStyleId()).isEqualTo(MapStyleId.OPENHIKES)
    }

    @Test
    fun terrainDarkPickedInDarkModeTurnsLightAtTheNextLaunchAndBack() = runTest {
        isPhoneDark = true
        val settings = settingsRepository()
        settings.setMapStyleId(MapStyleId.OPENHIKES_TERRAIN_DARK)

        isPhoneDark = false
        assertThat(settings.mapStyleId()).isEqualTo(MapStyleId.OPENHIKES_TERRAIN_DARK)
        darkModeAtLaunch.onAppOpened()
        assertThat(settings.mapStyleId()).isEqualTo(MapStyleId.OPENHIKES_TERRAIN)

        isPhoneDark = true
        darkModeAtLaunch.onAppOpened()
        assertThat(settings.mapStyleId()).isEqualTo(MapStyleId.OPENHIKES_TERRAIN_DARK)
    }

    @Test
    fun aLightMapPickedInDarkModeStaysAtTheNextLaunch() = runTest {
        isPhoneDark = true
        val settings = settingsRepository()
        settings.setMapStyleId(MapStyleId.OPENHIKES)

        darkModeAtLaunch.onAppOpened()

        assertThat(settings.mapStyleId()).isEqualTo(MapStyleId.OPENHIKES)
    }

    @Test
    fun aPickAfterThePhoneTurnedDarkIsDrawnAsPickedAndNeverAsItsCounterpart() = runTest {
        val settings = settingsRepository()
        settings.userSettings.map { it.mapStyleId }.distinctUntilChanged().test {
            assertThat(awaitItem()).isEqualTo(MapStyleId.OPENHIKES)

            isPhoneDark = true
            settings.setMapStyleId(MapStyleId.OPENHIKES_TERRAIN_DARK)
            assertThat(awaitItem()).isEqualTo(MapStyleId.OPENHIKES_TERRAIN_DARK)
            expectNoEvents()
        }

        // It went along with the dark phone, so it follows the phone back to light.
        isPhoneDark = false
        darkModeAtLaunch.onAppOpened()
        assertThat(settings.mapStyleId()).isEqualTo(MapStyleId.OPENHIKES_TERRAIN)
    }

    @Test
    fun aPickThatCouldNotBeSavedLeavesTheOnePickedBeforeItAsItWasDrawn() = runTest {
        val settings = settingsRepository()
        isPhoneDark = true
        settings.setMapStyleId(MapStyleId.OPENHIKES_TERRAIN_DARK)

        refusesWrites = true
        val failure = runCatching { settings.setMapStyleId(MapStyleId.OSM_RASTER) }.exceptionOrNull()

        assertThat(failure).isInstanceOf(IOException::class.java)
        assertThat(settings.mapStyleId()).isEqualTo(MapStyleId.OPENHIKES_TERRAIN_DARK)
    }

    @Test
    fun askingForTheOpenHikesMapPicksTheOneForThePhonesTheme() = runTest {
        isPhoneDark = true
        val settings = settingsRepository()
        settings.setMapStyleId(MapStyleId.OSM_RASTER)
        settings.useOpenHikesMap()
        assertThat(settings.mapStyleId()).isEqualTo(MapStyleId.OPENHIKES_DARK)

        isPhoneDark = false
        darkModeAtLaunch.onAppOpened()
        assertThat(settings.mapStyleId()).isEqualTo(MapStyleId.OPENHIKES)
    }

    @Test
    fun aRebuiltScreenIsALaunchOnlyInAProcessThatShowedNone() = runTest {
        val settings = settingsRepository()
        assertThat(settings.mapStyleId()).isEqualTo(MapStyleId.OPENHIKES)

        isPhoneDark = true
        darkModeAtLaunch.onScreenRestored()
        assertThat(settings.mapStyleId()).isEqualTo(MapStyleId.OPENHIKES_DARK)

        isPhoneDark = false
        darkModeAtLaunch.onScreenRestored()
        assertThat(settings.mapStyleId()).isEqualTo(MapStyleId.OPENHIKES_DARK)
    }

    private fun TestScope.settingsRepository(): UserSettingsRepository = OfflineFirstUserSettingsRepository(
        preferencesDataSource = OpenHikesPreferencesDataSource(
            RefusingStore(
                DataStoreFactory.create(
                    serializer = UserPreferencesSerializer,
                    scope = backgroundScope,
                    produceFile = { File(tempFolder.root, "map_style_prefs.pb") }
                )
            )
        ),
        ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        regionalUnits = RegionalUnitsSource(flowOf(RegionalUnits())),
        darkModeAtLaunch = darkModeAtLaunch,
        clock = TestClock()
    )

    private suspend fun UserSettingsRepository.mapStyleId(): String = userSettings.first().mapStyleId

    private inner class RefusingStore(private val real: DataStore<UserPreferences>) :
        DataStore<UserPreferences> by real {
        override suspend fun updateData(transform: suspend (t: UserPreferences) -> UserPreferences): UserPreferences {
            if (refusesWrites) throw IOException("No space left on device")
            return real.updateData(transform)
        }
    }
}
