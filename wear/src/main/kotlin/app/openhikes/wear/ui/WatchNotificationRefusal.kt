package app.openhikes.wear.ui

import android.content.Context
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The hiker can still allow notifications in Settings. A refusal belongs only to this watch. */
@Singleton
class WatchNotificationRefusal internal constructor(
    private val marker: () -> File,
    private val ioDispatcher: CoroutineDispatcher,
    private val scope: CoroutineScope
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        @ApplicationScope scope: CoroutineScope
    ) : this({ File(context.noBackupFilesDir, "notifications-refused") }, ioDispatcher, scope)

    @Volatile
    private var refused = false

    suspend fun wasRefused(): Boolean = withContext(ioDispatcher) { refused || marker().exists() }

    fun rememberRefusal() {
        refused = true
        scope.launch(ioDispatcher) {
            try {
                marker().createNewFile()
            } catch (_: IOException) {
                // Even with no space left, remember the answer for this process.
            }
        }
    }
}
