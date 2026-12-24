package app.openhikes

import android.content.Context
import android.database.sqlite.SQLiteCantOpenDatabaseException
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkInfo
import androidx.work.WorkerParameters
import androidx.work.impl.WorkManagerImpl
import androidx.work.impl.close
import androidx.work.impl.utils.ForceStopRunnable
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * WorkManager on a phone whose storage refuses its database, with the settings OpenHikes gives it.
 * The database cannot be opened because a folder with a file in it stands where it goes, which
 * SQLite answers as it answers a full disk and WorkManager cannot delete.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class WorkOnFullStorageTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val database = File(context.noBackupFilesDir, "androidx.work.workdb")
    private val threads = Executors.newFixedThreadPool(2)

    /** What a thread of the app would have ended the process with. */
    private val escaped = CopyOnWriteArrayList<Throwable>()
    private val phoneThreads = Executor { command ->
        threads.execute {
            try {
                command.run()
            } catch (@Suppress("TooGenericExceptionCaught") error: Throwable) {
                escaped += error
            }
        }
    }
    private val configuration = Configuration.Builder().keepRunningOnFullStorage(phoneThreads).build()

    @After
    fun tearDown() {
        threads.shutdownNow()
        assertThat(threads.awaitTermination(10, TimeUnit.SECONDS)).isTrue()
    }

    @Test
    fun withoutItsSettingsARefusedDatabaseEndsTheAppAtLaunch() {
        refuseDatabase()

        startWorkManager(Configuration.Builder().setTaskExecutor(phoneThreads).build()) { work ->
            assertThat(work.pruneWork().result.failure()).isNotNull()
        }

        assertThat(escaped.single().cause).isInstanceOf(SQLiteCantOpenDatabaseException::class.java)
    }

    @Test
    fun aRefusedDatabaseLeavesTheAppOpenAndWorkIsTakenOnceThereIsRoom() {
        refuseDatabase()

        startWorkManager(configuration) { work ->
            val request = OneTimeWorkRequest.from(AnyWorker::class.java)
            val refused = work.enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, request).result.failure()
            assertThat(refused).isInstanceOf(SQLiteCantOpenDatabaseException::class.java)
            assertThat(ShadowLog.getLogsForTag("OpenHikesWork")).hasSize(1)

            database.deleteRecursively()

            assertThat(work.enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, request).result.failure()).isNull()
            assertThat(work.getWorkInfosForUniqueWork(NAME).get().single().state).isNotEqualTo(WorkInfo.State.FAILED)
        }

        assertThat(escaped).isEmpty()
    }

    @Test
    fun aJobTheFullPhoneCannotNoteDownDoesNotEndTheApp() {
        for (refusal in listOf(SQLiteFullException(), SQLiteDiskIOException(), SQLiteCantOpenDatabaseException())) {
            configuration.taskExecutor.execute { throw refusal }
        }
        threads.shutdown()
        assertThat(threads.awaitTermination(10, TimeUnit.SECONDS)).isTrue()

        assertThat(escaped).isEmpty()
        assertThat(ShadowLog.getLogsForTag("OpenHikesWork")).hasSize(3)
    }

    /**
     * The database opens, but has no room for what a start writes: SQLite rolls the transaction back
     * by itself, and WorkManager's own rollback after it then fails with an error that hides the first.
     */
    @Test
    @Config(sdk = [35, 36])
    fun aStartWithNoRoomToPutTheQueueInOrderIsMadeUpForByTheNext() {
        startWorkManager(configuration) { work ->
            val request = OneTimeWorkRequest.Builder(AnyWorker::class.java).setInitialDelay(1, TimeUnit.DAYS).build()
            assertThat(work.enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, request).result.failure()).isNull()
            val queue = work.workDatabase.openHelper.writableDatabase
            // As a reboot leaves a job that was under way, on a phone that then has no room.
            queue.execSQL("UPDATE WorkSpec SET state = $RUNNING")
            queue.execSQL("CREATE INDEX large ON WorkSpec (CASE state WHEN $ENQUEUED THEN zeroblob(1000000) END)")
            queue.limitPages(1)

            work.startAgain()

            assertThat(ShadowLog.getLogsForTag("OpenHikesWork")).hasSize(1)
            assertThat(work.getWorkInfosForUniqueWork(NAME).get().single().state).isEqualTo(WorkInfo.State.RUNNING)

            queue.limitPages(100_000)
            work.startAgain()

            assertThat(work.getWorkInfosForUniqueWork(NAME).get().single().state).isEqualTo(WorkInfo.State.ENQUEUED)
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

            Configuration.Builder().keepRunningOnFullStorage().build().taskExecutor.execute { queued.countDown() }

            assertThat(queued.await(10, TimeUnit.SECONDS)).isTrue()
        } finally {
            computed.countDown()
        }
    }

    @Test
    fun everyOtherFailureStillEndsTheApp() {
        val others = listOf(
            SQLiteDatabaseCorruptException(),
            SQLiteConstraintException(),
            SQLiteException("no such table: WorkSpec (code 1 SQLITE_ERROR)"),
            IllegalStateException("Cannot initialize WorkManager in direct boot mode")
        )
        for (other in others) {
            val thrown = assertWithMessage("$other").that(
                assertThrows(Throwable::class.java) {
                    checkNotNull(configuration.initializationExceptionHandler).accept(other)
                }
            )
            thrown.isSameInstanceAs(other)
            configuration.taskExecutor.execute { throw other }
        }
        threads.shutdown()
        assertThat(threads.awaitTermination(10, TimeUnit.SECONDS)).isTrue()

        assertThat(escaped).containsExactlyElementsIn(others)
        assertThat(ShadowLog.getLogsForTag("OpenHikesWork")).isEmpty()
    }

    private fun refuseDatabase() {
        File(database, "in-the-way").apply { parentFile?.mkdirs() }.writeText("")
    }

    /** How large the database may grow, for the connection that writes: the one a transaction is given. */
    private fun SupportSQLiteDatabase.limitPages(count: Int) {
        beginTransaction()
        try {
            query("PRAGMA max_page_count = $count").use { assertThat(it.moveToFirst()).isTrue() }
            setTransactionSuccessful()
        } finally {
            endTransaction()
        }
    }

    /** What WorkManager does as its process starts. Throws what would have ended the app. */
    private fun WorkManagerImpl.startAgain() {
        val taskExecutor = Configuration.Builder().keepRunningOnFullStorage(Runnable::run).build().taskExecutor
        threads.submit { taskExecutor.execute(ForceStopRunnable(context, this)) }.get(30, TimeUnit.SECONDS)
    }

    private fun startWorkManager(configuration: Configuration, use: (WorkManagerImpl) -> Unit) {
        val work = WorkManagerImpl(context, configuration)
        try {
            use(work)
        } finally {
            work.close()
        }
    }

    private fun com.google.common.util.concurrent.ListenableFuture<*>.failure(): Throwable? =
        runCatching { get(30, TimeUnit.SECONDS) }.exceptionOrNull()?.let { (it as ExecutionException).cause }

    /** Never run: the queue is what is tested. */
    class AnyWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result = Result.success()
    }

    private companion object {
        const val NAME = "asked-for-on-a-full-phone"

        /** How WorkManager's database writes [WorkInfo.State.ENQUEUED] and [WorkInfo.State.RUNNING]. */
        const val ENQUEUED = 0
        const val RUNNING = 1
    }
}
