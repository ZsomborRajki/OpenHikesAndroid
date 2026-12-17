package app.openhikes.di

import app.openhikes.core.data.di.RecordingStartTownModule
import app.openhikes.core.model.RecordingStartTownSource
import app.openhikes.core.testing.FakeRecordingStartTownSource
import dagger.Module
import dagger.Provides
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import javax.inject.Singleton

/**
 * Replaces the map-tile town lookup with [FakeRecordingStartTownSource], which names no town unless
 * a journey gives it one.
 */
@Module
@TestInstallIn(
    components = [SingletonComponent::class],
    replaces = [RecordingStartTownModule::class]
)
object TestRecordingStartTownModule {
    @Provides
    @Singleton
    fun provideFakeRecordingStartTownSource(): FakeRecordingStartTownSource = FakeRecordingStartTownSource()

    @Provides
    @Singleton
    fun provideRecordingStartTownSource(fake: FakeRecordingStartTownSource): RecordingStartTownSource = fake
}
