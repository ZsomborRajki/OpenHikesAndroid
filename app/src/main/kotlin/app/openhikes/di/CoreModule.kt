package app.openhikes.di

import app.openhikes.BuildConfig
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.DefaultOpenHikesDispatchers
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.MainDispatcher
import app.openhikes.core.common.OpenHikesDispatchers
import app.openhikes.core.model.AppBuildInfo
import app.openhikes.core.model.CommunityCloudConfig
import app.openhikes.core.model.MapProviderKeys
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * Root Hilt bindings for dispatchers, build info, and map provider keys. The application coroutine
 * scope lives in [ApplicationScopeModule] so Robolectric journeys can replace it alone.
 */
@Module
@InstallIn(SingletonComponent::class)
object CoreModule {
    @Provides
    @Singleton
    @IoDispatcher
    @Suppress("InjectDispatcher")
    fun provideIoDispatcher(): CoroutineDispatcher = Dispatchers.IO

    @Provides
    @Singleton
    @DefaultDispatcher
    @Suppress("InjectDispatcher")
    fun provideDefaultDispatcher(): CoroutineDispatcher = Dispatchers.Default

    @Provides
    @Singleton
    @MainDispatcher
    fun provideMainDispatcher(): CoroutineDispatcher = Dispatchers.Main

    @Provides
    @Singleton
    fun provideOpenHikesDispatchers(
        @IoDispatcher io: CoroutineDispatcher,
        @DefaultDispatcher default: CoroutineDispatcher,
        @MainDispatcher main: CoroutineDispatcher
    ): OpenHikesDispatchers = DefaultOpenHikesDispatchers(
        io = io,
        default = default,
        main = main
    )

    @Provides
    @Singleton
    fun provideAppBuildInfo(): AppBuildInfo = AppBuildInfo(
        versionName = BuildConfig.VERSION_NAME,
        versionCode = BuildConfig.VERSION_CODE
    )

    @Provides
    @Singleton
    fun provideCommunityCloudConfig(): CommunityCloudConfig = CommunityCloudConfig(
        apiToken = BuildConfig.CLOUDKIT_API_TOKEN.takeIf { it.isNotBlank() },
        reportAddress = BuildConfig.COMMUNITY_REPORT_ADDRESS.takeIf { it.isNotBlank() },
        environment = BuildConfig.CLOUDKIT_ENVIRONMENT
    )

    @Provides
    @Singleton
    fun provideMapProviderKeys(): MapProviderKeys = MapProviderKeys(
        stadiaApiKey = BuildConfig.STADIA_API_KEY.takeIf { it.isNotBlank() },
        thunderforestApiKey = BuildConfig.THUNDERFOREST_API_KEY.takeIf { it.isNotBlank() }
    )
}
