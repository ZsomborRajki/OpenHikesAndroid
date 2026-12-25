package app.openhikes.feature.trailmaker

import app.openhikes.core.ui.navigation.EntryProviderInstaller
import app.openhikes.core.ui.navigation.HikeDetailRoute
import app.openhikes.core.ui.navigation.TrailMakerRoute
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

/**
 * Contributes the Trail Maker destination into the shared Navigation 3 graph.
 */
@Module
@InstallIn(SingletonComponent::class)
object TrailMakerNavigationModule {
    @Provides
    @IntoSet
    fun provideTrailMakerEntryProvider(): EntryProviderInstaller = { navigator ->
        entry<TrailMakerRoute> { route ->
            TrailMakerRoute(
                // A screen asked for from outside may cover this one by the time it is done.
                onBack = { navigator.removeRoutesMatching { it == route } },
                onSaved = { hikeId -> navigator.replace(route, HikeDetailRoute(hikeId)) },
                isBackRequested = navigator.backRequestedOn == route,
                isReturnedTo = navigator.returnedTo == route,
                onBackRequestTaken = { navigator.onBackRequestTaken(route) },
                onCollapseSheet = { navigator.collapseSheet() }
            )
        }
    }
}
