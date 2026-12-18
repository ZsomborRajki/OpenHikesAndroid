package app.openhikes.core.data.di

import android.content.Context
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.billing.SubscriptionStore
import app.openhikes.core.data.DefaultProEntitlementRepository
import app.openhikes.core.data.ProEntitlementRepository
import app.openhikes.core.datastore.ProEntitlementMemoryStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope

/**
 * Provides [ProEntitlementRepository] over the [SubscriptionStore] the application binds: Google
 * Play in `:app`, a fake in every test graph.
 */
@Module
@InstallIn(SingletonComponent::class)
object ProEntitlementModule {
    @Provides
    @Singleton
    internal fun provideProEntitlementRepository(
        store: SubscriptionStore,
        memory: ProEntitlementMemoryStore,
        @ApplicationScope scope: CoroutineScope,
        clock: OpenHikesClock,
        @ApplicationContext context: Context
    ): ProEntitlementRepository = DefaultProEntitlementRepository(
        store = store,
        memory = memory,
        scope = scope,
        clock = clock,
        packageName = context.packageName
    )
}
