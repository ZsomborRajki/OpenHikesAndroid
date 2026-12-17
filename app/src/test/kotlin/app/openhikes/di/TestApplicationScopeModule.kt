package app.openhikes.di

import android.content.Context
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.testing.ScopeClosingApplication
import dagger.Module
import dagger.Provides
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob

/**
 * Gives each Robolectric test an application scope that ends with it: the test's
 * [ScopeClosingApplication] cancels the scope and waits for its children before Robolectric resets
 * the Android environment, so no collector touches Android after its test is over.
 */
@Module
@TestInstallIn(
    components = [SingletonComponent::class],
    replaces = [ApplicationScopeModule::class]
)
object TestApplicationScopeModule {
    @Provides
    @Singleton
    @ApplicationScope
    fun provideApplicationScope(
        @ApplicationContext context: Context,
        @DefaultDispatcher defaultDispatcher: CoroutineDispatcher
    ): CoroutineScope {
        val application = checkNotNull(context.applicationContext as? ScopeClosingApplication) {
            "This Hilt test runs on ${context.applicationContext::class.java.name}, whose application scope " +
                "outlives the test. Name @Config(application = JourneyApplication_Application::class), " +
                "imported from app.openhikes.testing, in place of HiltTestApplication."
        }
        return CoroutineScope(SupervisorJob() + defaultDispatcher).also(application::closeOnTerminate)
    }
}
