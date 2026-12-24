package app.openhikes

import android.content.Context
import android.database.sqlite.SQLiteCantOpenDatabaseException
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteFullException
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkInfo
import androidx.work.WorkerParameters
import androidx.work.impl.WorkManagerImpl
import androidx.work.impl.close
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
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

    @Test
    fun everyOtherFailureStillEndsTheApp() {
        val others = listOf(
            SQLiteDatabaseCorruptException(),
            SQLiteConstraintException(),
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

    private fun startWorkManager(configuration: Configuration, use: (WorkManagerImpl) -> Unit) {
        val work = WorkManagerImpl(context, configuration)
        try {
            use(work)
        } finally {
            work.close()
        }
    }

    private fun com.google.common.util.concurrent.ListenableFuture<*>.failure(): Throwable? = try {
        get(30, TimeUnit.SECONDS)
        null
    } catch (error: ExecutionException) {
        error.cause
    }

    /** Never run: the queue is what is tested. */
    class AnyWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result = Result.success()
    }

    private companion object {
        const val NAME = "asked-for-on-a-full-phone"
    }
}
