package app.openhikes.di

import app.openhikes.core.data.WidgetUpdateDispatcher
import app.openhikes.core.testing.android.FakeWidgetUpdateDispatcher
import app.openhikes.widget.WidgetModule
import dagger.Binds
import dagger.Module
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import javax.inject.Singleton

/**
 * Replaces platform Glance/WorkManager/TileService refresh calls with [FakeWidgetUpdateDispatcher]
 * in Robolectric and Hilt integration tests.
 */
@Module
@TestInstallIn(
    components = [SingletonComponent::class],
    replaces = [WidgetModule::class]
)
interface TestWidgetModule {
    @Binds
    @Singleton
    fun bindWidgetUpdateDispatcher(impl: FakeWidgetUpdateDispatcher): WidgetUpdateDispatcher
}
