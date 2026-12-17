package app.openhikes.di

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.DefaultDispatcher
import dagger.Module
import dagger.hilt.EntryPoint
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob

/**
 * The application coroutine scope: work that outlives any screen, such as the recording engine's
 * feed collectors and the widget and shortcut publishers. On a phone it lasts as long as the
 * process, so nothing cancels it.
 *
 * Robolectric journeys replace this module with one whose scope ends with the test, because the
 * same collectors would otherwise keep running into the next test after Robolectric tears the
 * Android environment down.
 */
@Module
@InstallIn(SingletonComponent::class)
object ApplicationScopeModule {
    @Provides
    @Singleton
    @ApplicationScope
    fun provideApplicationScope(@DefaultDispatcher defaultDispatcher: CoroutineDispatcher): CoroutineScope =
        CoroutineScope(SupervisorJob() + defaultDispatcher)
}

/**
 * The application scope for code Hilt does not inject. A Robolectric test of the real
 * [app.openhikes.OpenHikesApplication] uses it to end the collectors the application starts.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface ApplicationScopeEntryPoint {
    @ApplicationScope
    fun applicationScope(): CoroutineScope
}
