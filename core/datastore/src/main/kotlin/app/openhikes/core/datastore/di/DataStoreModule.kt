package app.openhikes.core.datastore.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStoreFile
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.datastore.FirstRunTipsPreferences
import app.openhikes.core.datastore.FirstRunTipsSerializer
import app.openhikes.core.datastore.FirstRunTipsStore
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
 * Provides the singleton [DataStore] for [UserPreferences].
 */
@Module
@InstallIn(SingletonComponent::class)
object DataStoreModule {
    private const val PREFERENCES_FILE_NAME = "user_preferences.pb"
    private const val ISOLATED_DIR_NAME = "openhikes-test-datastore"
    private const val FIRST_RUN_TIPS_DIR_NAME = "datastore"
    private const val FIRST_RUN_TIPS_FILE_NAME = "first_run_tips.pb"
    private const val ISOLATED_TIPS_DIR_NAME = "openhikes-test-tips"

    @Provides
    @Singleton
    fun provideUserPreferencesDataStore(
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        @ApplicationScope applicationScope: CoroutineScope,
        launchConfigHolder: LaunchConfigHolder
    ): DataStore<UserPreferences> = DataStoreFactory.create(
        serializer = UserPreferencesSerializer,
        corruptionHandler = ReplaceFileCorruptionHandler { UserPreferences.getDefaultInstance() },
        scope = CoroutineScope(applicationScope.coroutineContext + ioDispatcher),
        produceFile = {
            if (launchConfigHolder.current.value.useIsolatedDataStore) {
                File(context.cacheDir, "$ISOLATED_DIR_NAME/user_preferences_${UUID.randomUUID()}.pb")
            } else {
                context.dataStoreFile(PREFERENCES_FILE_NAME)
            }
        }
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
                File(File(context.noBackupFilesDir, FIRST_RUN_TIPS_DIR_NAME), FIRST_RUN_TIPS_FILE_NAME)
            }
        }
    )

    @Provides
    @Singleton
    fun provideFirstRunTipsStore(dataStore: DataStore<FirstRunTipsPreferences>): FirstRunTipsStore =
        ProtoFirstRunTipsStore(dataStore)
}
