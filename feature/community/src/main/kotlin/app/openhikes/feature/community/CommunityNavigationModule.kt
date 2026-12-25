package app.openhikes.feature.community

import app.openhikes.core.ui.navigation.CommonsPhotoDetailRoute
import app.openhikes.core.ui.navigation.CommonsPhotoGroupRoute
import app.openhikes.core.ui.navigation.CommunityPhotoViewerRoute
import app.openhikes.core.ui.navigation.CommunityTrailPreviewRoute
import app.openhikes.core.ui.navigation.EntryProviderInstaller
import app.openhikes.core.ui.navigation.HikeDetailRoute
import app.openhikes.core.ui.navigation.TrailMakerRoute
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

/**
 * Registers `:feature:community` Navigation 3 destinations into the shared adaptive back stack.
 */
@Module
@InstallIn(SingletonComponent::class)
object CommunityNavigationModule {
    @Provides
    @IntoSet
    fun provideCommunityEntryProvider(): EntryProviderInstaller = { navigator ->
        entry<CommunityTrailPreviewRoute> { route ->
            CommunityTrailPreviewRoute(
                listingId = route.listingId,
                onBack = { navigator.pop() },
                onOpenSavedHike = { hikeId -> navigator.replaceTop(HikeDetailRoute(hikeId)) },
                onOpenPhoto = { ownerKey, photoId ->
                    navigator.navigate(CommunityPhotoViewerRoute(ownerKey = ownerKey, startPhotoId = photoId))
                },
                weatherChip = { trail -> navigator.weatherChip(trail, navigator::openForecast) }
            )
        }
        entry<CommunityPhotoViewerRoute> { route ->
            CommunityPhotoViewerRoute(
                ownerKey = route.ownerKey,
                startPhotoId = route.startPhotoId,
                onBack = { navigator.pop() },
                onShowOnMap = { photoId ->
                    navigator.closeOntoMap(route)
                    // An area photo's pin is its Commons card, so the card beneath turns to it.
                    val beneath = navigator.currentRoute
                    if (beneath is CommonsPhotoDetailRoute && beneath.photoId != photoId) {
                        navigator.replaceTop(CommonsPhotoDetailRoute(photoId))
                    }
                }
            )
        }
        entry<CommonsPhotoDetailRoute> { route ->
            CommonsPhotoDetailRoute(
                photoId = route.photoId,
                onBack = { navigator.pop() },
                onOpenViewer = { photoId ->
                    navigator.navigate(
                        CommunityPhotoViewerRoute(
                            ownerKey = CommunitySessionStore.AREA_OWNER_KEY,
                            startPhotoId = photoId
                        )
                    )
                },
                onNavigateToTrailMaker = { navigator.navigate(TrailMakerRoute) },
                onCollapseSheet = { navigator.collapseSheet() }
            )
        }
        entry<CommonsPhotoGroupRoute> { route ->
            CommonsPhotoGroupRoute(
                groupId = route.groupId,
                onBack = { navigator.pop() },
                onOpenPhoto = { photoId -> navigator.navigate(CommonsPhotoDetailRoute(photoId)) }
            )
        }
    }
}
