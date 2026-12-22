package app.openhikes.core.network.di

import app.openhikes.core.common.storage.DirectoryRefetchableCache
import app.openhikes.core.common.storage.RefetchableCache
import app.openhikes.core.network.BrowsedVectorTiles
import app.openhikes.core.network.CommonsPhotoMetaDir
import app.openhikes.core.network.ElevationSquaresDir
import app.openhikes.core.network.HikingRouteSquaresDir
import app.openhikes.core.network.OkHttpRefetchableCache
import app.openhikes.core.network.OverpassCuratedTrailsDir
import app.openhikes.core.network.OverpassPlacesDir
import app.openhikes.core.network.PlaceSquaresDir
import app.openhikes.core.network.PreviewTileOkHttpClient
import app.openhikes.core.network.RoutingSquaresDir
import app.openhikes.core.network.TrailCellsDir
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.ElementsIntoSet
import java.io.File
import okhttp3.OkHttpClient

/**
 * Contributes every network-layer store that holds only re-fetchable data to Settings'
 * *Map Cache*: the elevation, routing, place, trail, and hiking-route squares, the Overpass and Commons answers
 * kept for the area on screen, the OpenHikes map's tiles browsed, and the map-style preview tiles.
 *
 * Listed in one place on purpose. The catalog's HTTP cache is left out: it is a few kilobytes of
 * manifests, and its validators are what lets a changed catalog be noticed cheaply.
 */
@Module
@InstallIn(SingletonComponent::class)
object NetworkCacheModule {
    @Provides
    @ElementsIntoSet
    @Suppress("LongParameterList")
    fun provideNetworkRefetchableCaches(
        @ElevationSquaresDir elevationSquares: File,
        @RoutingSquaresDir routingSquares: File,
        @PlaceSquaresDir placeSquares: File,
        @TrailCellsDir trailCells: File,
        @OverpassCuratedTrailsDir curatedTrails: File,
        @OverpassPlacesDir overpassPlaces: File,
        @CommonsPhotoMetaDir commonsPhotoMeta: File,
        @HikingRouteSquaresDir hikingRouteSquares: File,
        browsedVectorTiles: BrowsedVectorTiles,
        @PreviewTileOkHttpClient previewTileClient: OkHttpClient
    ): Set<RefetchableCache> = buildSet {
        listOf(
            elevationSquares,
            routingSquares,
            placeSquares,
            trailCells,
            curatedTrails,
            overpassPlaces,
            commonsPhotoMeta,
            hikingRouteSquares
        ).mapTo(this, ::DirectoryRefetchableCache)
        add(browsedVectorTiles)
        previewTileClient.cache?.let { add(OkHttpRefetchableCache(it)) }
    }
}
