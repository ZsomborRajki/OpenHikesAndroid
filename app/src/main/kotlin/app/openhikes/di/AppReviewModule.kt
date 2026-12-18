package app.openhikes.di

import app.openhikes.core.common.AppReviewPrompt
import app.openhikes.review.PlayAppReviewPrompt
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Binds the store's rating prompt to Google Play's in-app review, alone in its module so test
 * graphs replace it with `FakeAppReviewPrompt` and no test ever reaches Play.
 */
@Module
@InstallIn(SingletonComponent::class)
interface AppReviewModule {
    @Binds
    @Singleton
    fun bindAppReviewPrompt(impl: PlayAppReviewPrompt): AppReviewPrompt
}
