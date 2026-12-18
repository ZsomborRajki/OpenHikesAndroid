package app.openhikes.di

import app.openhikes.core.common.AppReviewPrompt
import app.openhikes.core.testing.FakeAppReviewPrompt
import dagger.Binds
import dagger.Module
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import javax.inject.Singleton

/**
 * Keeps instrumented tests away from Google Play's rating prompt, which a debug build would
 * otherwise try to put over whatever the test is about to tap.
 */
@Module
@TestInstallIn(
    components = [SingletonComponent::class],
    replaces = [AppReviewModule::class]
)
interface AndroidTestAppReviewModule {
    @Binds
    @Singleton
    fun bindAppReviewPrompt(impl: FakeAppReviewPrompt): AppReviewPrompt
}
