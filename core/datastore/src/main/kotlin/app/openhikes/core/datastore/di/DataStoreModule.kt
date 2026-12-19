package app.openhikes.core.datastore.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStoreFile
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.datastore.ArmedTrailPreferences
import app.openhikes.core.datastore.ArmedTrailSerializer
import app.openhikes.core.datastore.FirstRunTipsPreferences
import app.openhikes.core.datastore.FirstRunTipsSerializer
import app.openhikes.core.datastore.FirstRunTipsStore
import app.openhikes.core.datastore.MapViewpointPreferences
import app.openhikes.core.datastore.MapViewpointSerializer
import app.openhikes.core.datastore.ProEntitlementMemory
import app.openhikes.core.datastore.ProEntitlementMemorySerializer
import app.openhikes.core.datastore.ProEntitlementMemoryStore
import app.openhikes.core.datastore.ProtoFirstRunTipsStore
import app.openhikes.core.datastore.ProtoProEntitlementMemoryStore
import app.openhikes.core.datastore.UserPreferences
import app.openhikes.core.datastore.UserPreferencesSerializer
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.util.UUID
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope

/**
 * Provides the singleton [DataStore] for [UserPreferences].
 */
@Module
@InstallIn(SingletonComponent::class)
object DataStoreModule {
    private const val PREFERENCES_FILE_NAME = "user_preferences.pb"
    private const val ISOLATED_DIR_NAME = "openhikes-test-datastore"
    private const val NO_BACKUP_DATASTORE_DIR_NAME = "datastore"
    private const val FIRST_RUN_TIPS_FILE_NAME = "first_run_tips.pb"
    private const val ISOLATED_TIPS_DIR_NAME = "openhikes-test-tips"
    private const val MAP_VIEWPOINT_FILE_NAME = "map_viewpoint.pb"
    private const val ISOLATED_VIEWPOINT_DIR_NAME = "openhikes-test-viewpoint"
    private const val ARMED_TRAIL_FILE_NAME = "armed_trail.pb"
    private const val ISOLATED_ARMED_TRAIL_DIR_NAME = "openhikes-test-armed-trail"
    private const val PRO_ENTITLEMENT_FILE_NAME = "pro_entitlement.pb"
    private const val ISOLATED_PRO_ENTITLEMENT_DIR_NAME = "openhikes-test-pro-entitlement"

    @Provides
    @Singleton
    fun provideUserPreferencesDataStore(
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        @ApplicationScope applicationScope: CoroutineScope,
        launchConfigHolder: LaunchConfigHolder
    ): DataStore<UserPreferences> = createUserPreferencesDataStore(
        scope = CoroutineScope(applicationScope.coroutineContext + ioDispatcher),
        produceFile = {
            if (launchConfigHolder.current.value.useIsolatedDataStore) {
                File(context.cacheDir, "$ISOLATED_DIR_NAME/user_preferences_${UUID.randomUUID()}.pb")
            } else {
                context.dataStoreFile(PREFERENCES_FILE_NAME)
            }
        }
    )

    /**
     * Production corruption handler for [UserPreferences]: replaces malformed bytes on disk with
     * [UserPreferencesSerializer.unreadableRecoveryValue] so automatic Wikimedia Commons searches
     * remain off after repair until the hiker opts back in.
     */
    fun userPreferencesCorruptionHandler(): ReplaceFileCorruptionHandler<UserPreferences> =
        ReplaceFileCorruptionHandler { UserPreferencesSerializer.unreadableRecoveryValue }

    /**
     * Creates a [UserPreferences] [DataStore] using the production serializer and corruption
     * handler.
     */
    fun createUserPreferencesDataStore(scope: CoroutineScope, produceFile: () -> File): DataStore<UserPreferences> =
        DataStoreFactory.create(
            serializer = UserPreferencesSerializer,
            corruptionHandler = userPreferencesCorruptionHandler(),
            scope = scope,
            produceFile = produceFile
        )

    @Provides
    @Singleton
    fun provideFirstRunTipsDataStore(
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        @ApplicationScope applicationScope: CoroutineScope,
        launchConfigHolder: LaunchConfigHolder
    ): DataStore<FirstRunTipsPreferences> = DataStoreFactory.create(
        serializer = FirstRunTipsSerializer,
        scope = CoroutineScope(applicationScope.coroutineContext + ioDispatcher),
        produceFile = {
            val config = launchConfigHolder.current.value
            if (config.useIsolatedDataStore || config.isUiTesting) {
                File(context.cacheDir, "$ISOLATED_TIPS_DIR_NAME/first_run_tips_${UUID.randomUUID()}.pb")
            } else {
                File(File(context.noBackupFilesDir, NO_BACKUP_DATASTORE_DIR_NAME), FIRST_RUN_TIPS_FILE_NAME)
            }
        }
    )

    /**
     * Where the map was last left. It reveals roughly where the hiker has been, so like the tips it
     * stays in `noBackupFilesDir`, out of cloud backups and device-to-device transfers. A corrupt
     * file only costs the saved spot, so it is replaced rather than failing reads.
     */
    @Provides
    @Singleton
    fun provideMapViewpointDataStore(
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        @ApplicationScope applicationScope: CoroutineScope,
        launchConfigHolder: LaunchConfigHolder
    ): DataStore<MapViewpointPreferences> = DataStoreFactory.create(
        serializer = MapViewpointSerializer,
        corruptionHandler = ReplaceFileCorruptionHandler { MapViewpointPreferences.getDefaultInstance() },
        scope = CoroutineScope(applicationScope.coroutineContext + ioDispatcher),
        produceFile = {
            val config = launchConfigHolder.current.value
            if (config.useIsolatedDataStore || config.isUiTesting) {
                File(context.cacheDir, "$ISOLATED_VIEWPOINT_DIR_NAME/map_viewpoint_${UUID.randomUUID()}.pb")
            } else {
                File(File(context.noBackupFilesDir, NO_BACKUP_DATASTORE_DIR_NAME), MAP_VIEWPOINT_FILE_NAME)
            }
        }
    )

    /**
     * The trail Background Trail Tracking is armed for, with a simplified copy of its line: which
     * trail the hiker means to walk next, so it stays in `noBackupFilesDir`, out of cloud backups
     * and device-to-device transfers, like `HikeLocalState`. A corrupt file only costs the arming.
     */
    @Provides
    @Singleton
    fun provideArmedTrailDataStore(
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        @ApplicationScope applicationScope: CoroutineScope,
        launchConfigHolder: LaunchConfigHolder
    ): DataStore<ArmedTrailPreferences> = DataStoreFactory.create(
        serializer = ArmedTrailSerializer,
        corruptionHandler = ReplaceFileCorruptionHandler { ArmedTrailPreferences.getDefaultInstance() },
        scope = CoroutineScope(applicationScope.coroutineContext + ioDispatcher),
        produceFile = {
            val config = launchConfigHolder.current.value
            if (config.useIsolatedDataStore || config.isUiTesting) {
                File(context.cacheDir, "$ISOLATED_ARMED_TRAIL_DIR_NAME/armed_trail_${UUID.randomUUID()}.pb")
            } else {
                File(File(context.noBackupFilesDir, NO_BACKUP_DATASTORE_DIR_NAME), ARMED_TRAIL_FILE_NAME)
            }
        }
    )

    /**
     * Google Play's last answer about OpenHikes Pro. Device-local like the tips: a restored backup or
     * a new phone asks Play afresh. A corrupt file only forgets the answer, so it is replaced.
     */
    @Provides
    @Singleton
    fun provideProEntitlementMemoryDataStore(
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        @ApplicationScope applicationScope: CoroutineScope,
        launchConfigHolder: LaunchConfigHolder
    ): DataStore<ProEntitlementMemory> = DataStoreFactory.create(
        serializer = ProEntitlementMemorySerializer,
        corruptionHandler = ReplaceFileCorruptionHandler { ProEntitlementMemory.getDefaultInstance() },
        scope = CoroutineScope(applicationScope.coroutineContext + ioDispatcher),
        produceFile = {
            val config = launchConfigHolder.current.value
            if (config.useIsolatedDataStore || config.isUiTesting) {
                File(context.cacheDir, "$ISOLATED_PRO_ENTITLEMENT_DIR_NAME/pro_entitlement_${UUID.randomUUID()}.pb")
            } else {
                File(File(context.noBackupFilesDir, NO_BACKUP_DATASTORE_DIR_NAME), PRO_ENTITLEMENT_FILE_NAME)
            }
        }
    )

    @Provides
    @Singleton
    fun provideProEntitlementMemoryStore(dataStore: DataStore<ProEntitlementMemory>): ProEntitlementMemoryStore =
        ProtoProEntitlementMemoryStore(dataStore)

    @Provides
    @Singleton
    fun provideFirstRunTipsStore(dataStore: DataStore<FirstRunTipsPreferences>): FirstRunTipsStore =
        ProtoFirstRunTipsStore(dataStore)
}
