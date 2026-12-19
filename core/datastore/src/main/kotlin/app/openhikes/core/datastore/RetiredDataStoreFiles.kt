package app.openhikes.core.datastore

import android.content.Context
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.datastore.di.DataStoreModule
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Deletes, at every start and off the main thread, the stores earlier versions of the app kept on
 * this device and this one no longer reads, so nothing of them stays behind.
 *
 * - `pro_entitlement.pb`: Google Play's last answer about OpenHikes Pro, the subscription earlier
 *   Android versions sold, which the app no longer offers, and `pro_entitlement.pb.tmp`, the
 *   scratch copy DataStore writes beside it and renames over it, left behind by a process killed
 *   between the two.
 *
 * It deletes only these named files and reads nothing, the hike library least of all, so a launch
 * whose library could not be opened deletes the same and no more. A file already gone costs nothing.
 */
@Singleton
class RetiredDataStoreFiles internal constructor(
    private val noBackupFilesDir: File,
    private val ioDispatcher: CoroutineDispatcher,
    private val scope: CoroutineScope
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        @ApplicationScope scope: CoroutineScope
    ) : this(context.noBackupFilesDir, ioDispatcher, scope)

    fun start() {
        scope.launch(ioDispatcher) {
            val directory = File(noBackupFilesDir, DataStoreModule.NO_BACKUP_DATASTORE_DIR_NAME)
            RETIRED_FILE_NAMES.forEach { name -> File(directory, name).delete() }
        }
    }

    private companion object {
        val RETIRED_FILE_NAMES = listOf("pro_entitlement.pb", "pro_entitlement.pb.tmp")
    }
}
