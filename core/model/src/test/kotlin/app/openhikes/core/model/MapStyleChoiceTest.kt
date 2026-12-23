package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MapStyleChoiceTest {
    @Test
    fun aHikerWhoPickedNoMapGetsTheOneForThePhonesTheme() {
        assertThat(MapStyleChoice.styleIdAtLaunch(null, darkMode = true)).isEqualTo(MapStyleId.OPENHIKES_DARK)
        assertThat(MapStyleChoice.styleIdAtLaunch(null, darkMode = false)).isEqualTo(MapStyleId.OPENHIKES)
    }

    @Test
    fun aMapPickedAlongWithThePhonesThemeSwitchesSidesWithIt() {
        assertSwitches(MapStyleId.OPENHIKES, MapStyleId.OPENHIKES_DARK)
        assertSwitches(MapStyleId.OPENHIKES_TERRAIN, MapStyleId.OPENHIKES_TERRAIN_DARK)
    }

    @Test
    fun aMapPickedAgainstThePhonesThemeStaysInBothThemes() {
        for (darkMode in listOf(false, true)) {
            for (id in listOf(MapStyleId.OPENHIKES, MapStyleId.OPENHIKES_TERRAIN)) {
                assertThat(MapStyleChoice(id, pickedInDarkMode = true).atLaunch(darkMode)).isEqualTo(id)
            }
            for (id in listOf(MapStyleId.OPENHIKES_DARK, MapStyleId.OPENHIKES_TERRAIN_DARK)) {
                assertThat(MapStyleChoice(id, pickedInDarkMode = false).atLaunch(darkMode)).isEqualTo(id)
            }
        }
    }

    @Test
    fun aMapDrawnOneWayOnlyStaysWhateverThePhonesTheme() {
        for (id in listOf(MapStyleId.OPENFREEMAP, MapStyleId.OSM_RASTER)) {
            for (picked in listOf(null, false, true)) {
                assertThat(MapStyleChoice(id, picked).atLaunch(darkMode = true)).isEqualTo(id)
                assertThat(MapStyleChoice(id, picked).atLaunch(darkMode = false)).isEqualTo(id)
            }
        }
    }

    @Test
    fun aMapPickedBeforeThePhonesThemeWasKeptFollowsThePhone() {
        val choice = MapStyleChoice(MapStyleId.OPENHIKES_TERRAIN_DARK, pickedInDarkMode = null)

        assertThat(choice.atLaunch(darkMode = false)).isEqualTo(MapStyleId.OPENHIKES_TERRAIN)
        assertThat(choice.atLaunch(darkMode = true)).isEqualTo(MapStyleId.OPENHIKES_TERRAIN_DARK)
    }

    @Test
    fun aPickedMapNoLongerOfferedGivesTheDefaultForThePhonesTheme() {
        val choice = MapStyleChoice("stadia_outdoors", pickedInDarkMode = true)

        assertThat(choice.atLaunch(darkMode = true)).isEqualTo(MapStyleId.OPENHIKES_DARK)
        assertThat(choice.atLaunch(darkMode = false)).isEqualTo(MapStyleId.OPENHIKES)
    }

    private fun assertSwitches(lightId: String, darkId: String) {
        for (choice in listOf(MapStyleChoice(lightId, false), MapStyleChoice(darkId, true))) {
            assertThat(choice.atLaunch(darkMode = false)).isEqualTo(lightId)
            assertThat(choice.atLaunch(darkMode = true)).isEqualTo(darkId)
        }
    }

    private fun MapStyleChoice.atLaunch(darkMode: Boolean) = MapStyleChoice.styleIdAtLaunch(this, darkMode)
}
