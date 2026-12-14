package app.openhikes.core.data.di

import app.openhikes.core.data.HealthConnectGateway
import app.openhikes.core.data.PlatformHealthConnectGateway
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Binds the real Health Connect client on its own, so test graphs replace it with a fake and never
 * touch the hiker's Health Connect store.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class HealthConnectModule {
    @Binds
    @Singleton
    internal abstract fun bindHealthConnectGateway(impl: PlatformHealthConnectGateway): HealthConnectGateway
}
