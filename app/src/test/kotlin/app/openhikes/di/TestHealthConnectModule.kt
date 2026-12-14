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
 * Replaces the hiker's Health Connect store with [FakeHealthConnectGateway] in Robolectric and
 * Hilt integration tests.
 */
@Module
@TestInstallIn(
    components = [SingletonComponent::class],
    replaces = [HealthConnectModule::class]
)
interface TestHealthConnectModule {
    @Binds
    @Singleton
    fun bindHealthConnectGateway(impl: FakeHealthConnectGateway): HealthConnectGateway
}
