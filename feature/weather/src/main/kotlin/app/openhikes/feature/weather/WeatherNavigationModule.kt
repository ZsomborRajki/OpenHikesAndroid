package app.openhikes.feature.weather

import app.openhikes.core.ui.navigation.EntryProviderInstaller
import app.openhikes.core.ui.navigation.WeatherDetailRoute
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

/**
 * Registers [WeatherDetailRoute] into the shared Navigation 3 entry provider graph.
 */
@Module
@InstallIn(SingletonComponent::class)
object WeatherNavigationModule {
    @Provides
    @IntoSet
    fun provideWeatherEntryProvider(): EntryProviderInstaller = { navigator ->
        entry<WeatherDetailRoute> {
            WeatherDetailRoute(
                onClose = { navigator.pop() }
            )
        }
    }
}
