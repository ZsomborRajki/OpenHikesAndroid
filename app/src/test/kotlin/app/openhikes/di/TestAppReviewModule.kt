package app.openhikes.di

import app.openhikes.core.common.AppReviewPrompt
import app.openhikes.core.testing.FakeAppReviewPrompt
import dagger.Binds
import dagger.Module
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import javax.inject.Singleton

/**
 * Replaces Google Play's rating prompt with [FakeAppReviewPrompt] in Robolectric and Hilt
 * integration tests, so a journey that names a recording or finishes a trail never reaches Play.
 */
@Module
@TestInstallIn(
    components = [SingletonComponent::class],
    replaces = [AppReviewModule::class]
)
interface TestAppReviewModule {
    @Binds
    @Singleton
    fun bindAppReviewPrompt(impl: FakeAppReviewPrompt): AppReviewPrompt
}
