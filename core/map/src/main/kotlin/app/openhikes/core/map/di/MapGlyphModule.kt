package app.openhikes.core.map.di

import app.openhikes.core.map.AndroidGlyphRasterizer
import app.openhikes.core.map.GlyphRasterizer
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Provides the [GlyphRasterizer] drawing the map's names from the phone's own font. It stays apart
 * from [MapModule] because the map runtime needs it even where tests replace the renderer.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class MapGlyphModule {
    @Binds
    internal abstract fun bindGlyphRasterizer(impl: AndroidGlyphRasterizer): GlyphRasterizer
}
