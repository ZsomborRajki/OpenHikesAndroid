package app.openhikes.wear

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteFullException
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkInfo
import androidx.work.impl.WorkManagerImpl
import androidx.work.impl.close
import app.openhikes.wear.record.WorkManagerWatchWalkRetryScheduler
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * The watch app's own WorkManager settings on a watch whose storage refuses WorkManager's database.
 * It cannot be opened because a folder with a file in it stands where it goes, which SQLite answers
 * as it answers a full disk and WorkManager cannot delete.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class WorkOnFullStorageTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val database = File(context.noBackupFilesDir, "androidx.work.workdb")
    private val configuration = OpenHikesWatchApplication().workManagerConfiguration

    /** What a thread of the app would have ended the process with. */
    private val escaped = CopyOnWriteArrayList<Throwable>()
    private val previousHandler = Thread.getDefaultUncaughtExceptionHandler()

    @Before
    fun setUp() {
        Thread.setDefaultUncaughtExceptionHandler { _, error -> escaped += error }
    }

    @After
    fun tearDown() {
        WorkManagerImpl.setDelegate(null)
        Thread.setDefaultUncaughtExceptionHandler(previousHandler)
    }

    @Test
    fun aRefusedDatabaseLeavesTheAppOpenAndTheNextRoundsRetryIsTakenOnceThereIsRoom() {
        File(database, "in-the-way").apply { parentFile?.mkdirs() }.writeText("")
        val work = WorkManagerImpl(context, configuration)
        try {
            WorkManagerImpl.setDelegate(work)
            val scheduler = WorkManagerWatchWalkRetryScheduler(context)

            scheduler.arm()
            val refused = work.pruneWork().result
            assertThrows(ExecutionException::class.java) { assertThat(refused.get(30, TimeUnit.SECONDS)).isNull() }
            assertThat(ShadowLog.getLogsForTag("OpenHikesWork")).hasSize(1)

            database.deleteRecursively()
            scheduler.arm()

            val retry = work.getWorkInfosForUniqueWork(WorkManagerWatchWalkRetryScheduler.UNIQUE_WORK_NAME)
                .get(30, TimeUnit.SECONDS)
            assertThat(retry.single().state).isEqualTo(WorkInfo.State.ENQUEUED)
        } finally {
            work.close()
        }
        assertThat(escaped).isEmpty()
    }

    @Test
    fun onlyARefusalByTheStorageIsSetAside() {
        val handler = checkNotNull(configuration.initializationExceptionHandler)

        handler.accept(IllegalStateException("The file system is in a bad state", SQLiteFullException()))
        for (other in listOf(SQLiteDatabaseCorruptException(), SQLiteConstraintException(), IllegalStateException())) {
            assertThat(assertThrows(Throwable::class.java) { handler.accept(other) }).isSameInstanceAs(other)
        }
    }
}
