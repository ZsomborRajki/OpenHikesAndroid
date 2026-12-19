package app.openhikes.di

import app.openhikes.BuildConfig
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.DefaultOpenHikesDispatchers
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.MainDispatcher
import app.openhikes.core.common.OpenHikesDispatchers
import app.openhikes.core.model.AppBuildInfo
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * Root Hilt bindings for dispatchers and build info. The application coroutine scope lives in
 * [ApplicationScopeModule] so Robolectric journeys can replace it alone.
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
}
