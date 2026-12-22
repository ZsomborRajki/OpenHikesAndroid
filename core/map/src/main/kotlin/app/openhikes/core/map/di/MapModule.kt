package app.openhikes.core.map.di

import app.openhikes.core.common.storage.RefetchableCache
import app.openhikes.core.map.BrowsedTileKeeper
import app.openhikes.core.map.KeptVectorTiles
import app.openhikes.core.map.LiveMapStylePreviewProvider
import app.openhikes.core.map.MapLibreAmbientCache
import app.openhikes.core.map.MapLibreOffscreenMapDrawer
import app.openhikes.core.map.MapLibreTrailMapPictureRenderer
import app.openhikes.core.map.MapLibreTrailMapRenderer
import app.openhikes.core.map.MapStylePreviewProvider
import app.openhikes.core.map.MapTileRefusalWatch
import app.openhikes.core.map.MapTileRefusals
import app.openhikes.core.map.OffscreenMapDrawer
import app.openhikes.core.map.TrailMapPictureRenderer
import app.openhikes.core.map.TrailMapRenderer
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Singleton

/**
 * Production Hilt bindings for [TrailMapRenderer], [TrailMapPictureRenderer], [MapStylePreviewProvider],
 * what the map hears of refused tiles ([MapTileRefusals]), and MapLibre's ambient tile cache as one
 * of Settings' re-fetchable caches.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class MapModule {
    @Binds
    @Singleton
    internal abstract fun bindTrailMapRenderer(impl: MapLibreTrailMapRenderer): TrailMapRenderer

    @Binds
    @Singleton
    internal abstract fun bindTrailMapPictureRenderer(impl: MapLibreTrailMapPictureRenderer): TrailMapPictureRenderer

    @Binds
    @Singleton
    internal abstract fun bindMapStylePreviewProvider(impl: LiveMapStylePreviewProvider): MapStylePreviewProvider

    @Binds
    internal abstract fun bindOffscreenMapDrawer(impl: MapLibreOffscreenMapDrawer): OffscreenMapDrawer

    @Binds
    internal abstract fun bindMapTileRefusals(impl: MapTileRefusalWatch): MapTileRefusals

    @Binds
    @IntoSet
    internal abstract fun bindMapLibreAmbientCache(impl: MapLibreAmbientCache): RefetchableCache

    @Binds
    internal abstract fun bindKeptVectorTiles(impl: BrowsedTileKeeper): KeptVectorTiles
}
