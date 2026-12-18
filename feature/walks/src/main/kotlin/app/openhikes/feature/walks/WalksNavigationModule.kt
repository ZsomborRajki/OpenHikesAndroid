package app.openhikes.feature.walks

import app.openhikes.core.ui.navigation.EntryProviderInstaller
import app.openhikes.core.ui.navigation.HikePhotoViewerRoute
import app.openhikes.core.ui.navigation.PhotoDiscoveryRoute
import app.openhikes.core.ui.navigation.WalkShareRoute
import app.openhikes.core.ui.navigation.WalkSummaryRoute
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Singleton

/**
 * Contributes the finished hike summary and shareable walk photo card destinations into the shared
 * Navigation 3 graph. The summary opens the hike's photo viewer and *Find Photos of This Hike* the
 * way the hike's own screen does.
 */
@Module
@InstallIn(SingletonComponent::class)
object WalksNavigationModule {
    @Provides
    @IntoSet
    fun provideWalksEntryProvider(): EntryProviderInstaller = { navigator ->
        entry<WalkSummaryRoute> { route ->
            WalkSummaryRoute(
                hikeId = route.hikeId,
                walkId = route.walkId,
                onBack = { navigator.pop() },
                onCollapseSheet = { navigator.collapseSheet() },
                onShare = { navigator.navigate(WalkShareRoute(hikeId = route.hikeId, walkId = route.walkId)) },
                onOpenPhoto = { photoId -> navigator.navigate(HikePhotoViewerRoute(route.hikeId, photoId)) },
                onFindPhotos = { navigator.navigate(PhotoDiscoveryRoute(route.hikeId)) }
            )
        }
        entry<WalkShareRoute> { route ->
            WalkShareRoute(
                hikeId = route.hikeId,
                walkId = route.walkId,
                onClose = { navigator.pop() }
            )
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal interface WalksBindingsModule {
    @Binds
    @Singleton
    fun bindWalkShareCardExporter(impl: DefaultWalkShareCardExporter): WalkShareCardExporter

    @Binds
    @Singleton
    fun bindWalkSharePhotoReader(impl: ContentResolverWalkSharePhotoReader): WalkSharePhotoReader
}
