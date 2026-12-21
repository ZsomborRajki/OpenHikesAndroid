package app.openhikes.feature.settings

import app.openhikes.core.ui.navigation.EntryProviderInstaller
import app.openhikes.core.ui.navigation.OfflineMapsRoute
import app.openhikes.core.ui.navigation.PARENT_VIEW_MODEL_STORE
import app.openhikes.core.ui.navigation.SettingsCategoryRoute
import app.openhikes.core.ui.navigation.SettingsRoute
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

/**
 * The menu owns pending writes, retries and storage measurements across category changes.
 * Both ways into Offline Maps return to the page that opened it.
 */
@Module
@InstallIn(SingletonComponent::class)
object SettingsNavigationModule {
    private const val SETTINGS_KEY = "settings"

    @Provides
    @IntoSet
    fun provideSettingsEntryProvider(): EntryProviderInstaller = { navigator ->
        val openOfflineMaps = { navigator.navigate(OfflineMapsRoute(overMap = false)) }
        entry<SettingsRoute>(clazzContentKey = { SETTINGS_KEY }) {
            SettingsRoute(
                onClose = { navigator.pop() },
                onOpenCategory = { category -> navigator.navigate(SettingsCategoryRoute(category)) },
                onOpenOfflineMaps = openOfflineMaps
            )
        }
        entry<SettingsCategoryRoute>(metadata = mapOf(PARENT_VIEW_MODEL_STORE to SETTINGS_KEY)) { page ->
            SettingsCategoryRoute(
                category = page.category,
                onBack = { navigator.pop() },
                onOpenOfflineMaps = openOfflineMaps
            )
        }
    }
}
