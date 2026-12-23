package app.openhikes.shell

import app.openhikes.core.model.HikeId
import app.openhikes.core.ui.navigation.HikePhotoViewerRoute
import app.openhikes.core.ui.navigation.MapHomeRoute
import app.openhikes.core.ui.navigation.OfflineMapsRoute
import app.openhikes.core.ui.navigation.SettingsCategory
import app.openhikes.core.ui.navigation.SettingsCategoryRoute
import app.openhikes.core.ui.navigation.SettingsRoute
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class SettingsPlacementTest {
    @Test
    fun settingsAndItsPagesFillThePhonesWindowAndStayInTheSidePanel() {
        val pages = SettingsCategory.entries.map(::SettingsCategoryRoute) +
            listOf(SettingsRoute, OfflineMapsRoute(overMap = false))

        pages.forEach { page ->
            assertWithMessage("$page").that(page.isSettingsPage).isTrue()
            assertWithMessage("$page").that(page.fillsWindow(ShellLayout.BOTTOM_SHEET)).isTrue()
            assertWithMessage("$page").that(page.fillsWindow(ShellLayout.SIDE_PANEL)).isFalse()
        }
    }

    @Test
    fun offlineMapsOpenedOverTheMapKeepsTheMapInSight() {
        val overMap = OfflineMapsRoute(overMap = true)

        assertThat(overMap.isSettingsPage).isFalse()
        assertThat(overMap.fillsWindow(ShellLayout.BOTTOM_SHEET)).isFalse()
        assertThat(MapHomeRoute.fillsWindow(ShellLayout.BOTTOM_SHEET)).isFalse()
    }

    @Test
    fun aPhotoFillsTheWindowInEveryLayout() {
        val photo = HikePhotoViewerRoute(HikeId("hike"), startPhotoId = "photo")

        ShellLayout.entries.forEach { layout -> assertThat(photo.fillsWindow(layout)).isTrue() }
    }
}
