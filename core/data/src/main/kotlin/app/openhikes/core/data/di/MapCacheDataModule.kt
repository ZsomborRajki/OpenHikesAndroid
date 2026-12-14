package app.openhikes.core.data.di

import app.openhikes.core.common.storage.RefetchableCache
import app.openhikes.core.data.DefaultMapCacheRepository
import app.openhikes.core.data.MapCacheRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.Multibinds
import javax.inject.Singleton

/**
 * Binds [MapCacheRepository] over the set of [RefetchableCache]s other modules contribute.
 *
 * The set is declared here so a graph whose map module is replaced by a fake still resolves.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class MapCacheDataModule {
    @Multibinds
    internal abstract fun refetchableCaches(): Set<RefetchableCache>

    @Binds
    @Singleton
    internal abstract fun bindMapCacheRepository(impl: DefaultMapCacheRepository): MapCacheRepository
}
