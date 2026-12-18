package app.openhikes.core.network.di

import app.openhikes.core.network.CloudKitAssetHosts
import app.openhikes.core.network.CloudKitBaseUrl
import app.openhikes.core.network.CloudKitPublishedHikeSource
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Where CloudKit Web Services is, and which hosts a published hike's files may come from. The
 * read-only token and the container's environment come from the app's `CommunityCloudConfig`.
 */
@Module
@InstallIn(SingletonComponent::class)
object CloudKitModule {
    @Provides
    @Singleton
    @CloudKitBaseUrl
    fun provideCloudKitBaseUrl(): String = CloudKitPublishedHikeSource.DEFAULT_BASE_URL

    @Provides
    @Singleton
    fun provideCloudKitAssetHosts(): CloudKitAssetHosts = CloudKitAssetHosts.APPLE
}
