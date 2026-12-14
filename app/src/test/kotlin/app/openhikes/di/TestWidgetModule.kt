package app.openhikes.di

import app.openhikes.core.data.TrailWidgetPins
import app.openhikes.core.data.WidgetSnapshotStore
import app.openhikes.core.data.WidgetUpdateDispatcher
import app.openhikes.core.testing.android.FakeTrailWidgetPins
import app.openhikes.core.testing.android.FakeWidgetUpdateDispatcher
import app.openhikes.widget.InstalledTrailWidgetPins
import app.openhikes.widget.WidgetModule
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import javax.inject.Singleton

/**
 * Replaces platform Glance/WorkManager/TileService refresh calls with [FakeWidgetUpdateDispatcher],
 * and per-widget Glance pins with [FakeTrailWidgetPins], in Robolectric and Hilt integration tests.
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

    @Binds
    @Singleton
    fun bindTrailWidgetPins(impl: FakeTrailWidgetPins): TrailWidgetPins

    companion object {
        /** Robolectric places no Glance widgets, so every pinned snapshot stands for a placed widget. */
        @Provides
        fun provideInstalledTrailWidgetPins(snapshotStore: WidgetSnapshotStore): InstalledTrailWidgetPins =
            InstalledTrailWidgetPins { snapshotStore.listPinnedHikeIds() }
    }
}
