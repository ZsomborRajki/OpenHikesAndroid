package app.openhikes.core.datastore.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStoreFile
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.datastore.ArmedTrailPreferences
import app.openhikes.core.datastore.ArmedTrailSerializer
import app.openhikes.core.datastore.FirstRunTipsPreferences
import app.openhikes.core.datastore.FirstRunTipsSerializer
import app.openhikes.core.datastore.FirstRunTipsStore
import app.openhikes.core.datastore.MapViewpointPreferences
import app.openhikes.core.datastore.MapViewpointSerializer
import app.openhikes.core.datastore.ProtoFirstRunTipsStore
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
 * Provides singleton [DataStore] instances for user preferences, first-run tips, the last map
 * viewpoint and the armed trail. The latter three live in no-backup storage.
 */
@Module
@InstallIn(SingletonComponent::class)
object DataStoreModule {
    private const val PREFERENCES_FILE_NAME = "user_preferences.pb"
    private const val ISOLATED_DIR_NAME = "openhikes-test-datastore"
    internal const val NO_BACKUP_DATASTORE_DIR_NAME = "datastore"
    private const val FIRST_RUN_TIPS_FILE_NAME = "first_run_tips.pb"
    private const val ISOLATED_TIPS_DIR_NAME = "openhikes-test-tips"
    private const val MAP_VIEWPOINT_FILE_NAME = "map_viewpoint.pb"
    private const val ISOLATED_VIEWPOINT_DIR_NAME = "openhikes-test-viewpoint"
    private const val ARMED_TRAIL_FILE_NAME = "armed_trail.pb"
    private const val ISOLATED_ARMED_TRAIL_DIR_NAME = "openhikes-test-armed-trail"

    @Provides
    @Singleton
    fun provideUserPreferencesDataStore(
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        @ApplicationScope applicationScope: CoroutineScope,
        launchConfigHolder: LaunchConfigHolder,
        clock: OpenHikesClock
    ): DataStore<UserPreferences> = createUserPreferencesDataStore(
        scope = CoroutineScope(applicationScope.coroutineContext + ioDispatcher),
        clock = clock,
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
    fun userPreferencesCorruptionHandler(clock: OpenHikesClock): ReplaceFileCorruptionHandler<UserPreferences> =
        ReplaceFileCorruptionHandler { UserPreferencesSerializer.unreadableRecoveryValue(clock) }

    /**
     * Creates a [UserPreferences] [DataStore] using the production serializer and corruption
     * handler.
     */
    fun createUserPreferencesDataStore(
        scope: CoroutineScope,
        clock: OpenHikesClock,
        produceFile: () -> File
    ): DataStore<UserPreferences> = DataStoreFactory.create(
        serializer = UserPreferencesSerializer,
        corruptionHandler = userPreferencesCorruptionHandler(clock),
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

    @Provides
    @Singleton
    fun provideFirstRunTipsStore(dataStore: DataStore<FirstRunTipsPreferences>): FirstRunTipsStore =
        ProtoFirstRunTipsStore(dataStore)
}
