package app.openhikes.di

import app.openhikes.core.data.HealthConnectGateway
import app.openhikes.core.data.di.HealthConnectModule
import app.openhikes.core.testing.android.FakeHealthConnectGateway
import dagger.Binds
import dagger.Module
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import javax.inject.Singleton

/**
 * Keeps instrumented tests away from the device's real Health Connect store.
 */
@Module
@TestInstallIn(
    components = [SingletonComponent::class],
    replaces = [HealthConnectModule::class]
)
interface AndroidTestHealthConnectModule {
    @Binds
    @Singleton
    fun bindHealthConnectGateway(impl: FakeHealthConnectGateway): HealthConnectGateway
}
