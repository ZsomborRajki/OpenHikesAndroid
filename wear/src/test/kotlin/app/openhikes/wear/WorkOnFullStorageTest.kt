package app.openhikes.wear

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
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

    /** At launch a large library keeps every thread the app computes on busy, which must not hold the queue up. */
    @Test
    @Suppress("InjectDispatcher") // The very threads that the app computes on.
    fun theQueueDoesNotWaitForWhatTheAppComputes() {
        val computed = CountDownLatch(1)
        val queued = CountDownLatch(1)
        try {
            repeat(maxOf(2, Runtime.getRuntime().availableProcessors())) {
                Dispatchers.Default.asExecutor().execute { computed.await() }
            }

            configuration.taskExecutor.execute { queued.countDown() }

            assertThat(queued.await(10, TimeUnit.SECONDS)).isTrue()
        } finally {
            computed.countDown()
        }
    }

    @Test
    @Config(sdk = [35, 36])
    fun onlyARefusalByTheStorageIsSetAside() {
        val handler = checkNotNull(configuration.initializationExceptionHandler)

        handler.accept(IllegalStateException("The file system is in a bad state", SQLiteFullException()))
        handler.accept(refusalInATransaction())
        val others = listOf(
            SQLiteDatabaseCorruptException(),
            SQLiteConstraintException(),
            SQLiteException("no such table: WorkSpec (code 1 SQLITE_ERROR)"),
            IllegalStateException()
        )
        for (other in others) {
            assertThat(assertThrows(Throwable::class.java) { handler.accept(other) }).isSameInstanceAs(other)
        }
    }

    /**
     * What the platform throws once SQLite has no room in the middle of a transaction and rolls it back
     * by itself: the platform's own rollback after that fails, and hides why.
     */
    private fun refusalInATransaction(): SQLiteException = assertThrows(SQLiteException::class.java) {
        SQLiteDatabase.create(null).use { full ->
            full.execSQL("CREATE TABLE taken (bytes BLOB)")
            full.rawQuery("PRAGMA max_page_count = 1", null).use { assertThat(it.moveToFirst()).isTrue() }
            full.beginTransaction()
            try {
                full.execSQL("INSERT INTO taken VALUES (zeroblob(1000000))")
            } finally {
                full.endTransaction()
            }
        }
    }
}
