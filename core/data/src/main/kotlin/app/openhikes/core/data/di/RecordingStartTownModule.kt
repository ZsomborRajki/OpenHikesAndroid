package app.openhikes.core.data.di

import app.openhikes.core.data.MapDataRecordingStartTownSource
import app.openhikes.core.model.RecordingStartTownSource
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Binds the town a recording started in to the map's own tiles. A module of its own so journeys
 * can answer with a fake town, or none, without replacing the rest of the data layer.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class RecordingStartTownModule {
    @Binds
    @Singleton
    internal abstract fun bindRecordingStartTownSource(impl: MapDataRecordingStartTownSource): RecordingStartTownSource
}
