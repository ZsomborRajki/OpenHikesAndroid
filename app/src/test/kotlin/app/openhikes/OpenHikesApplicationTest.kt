package app.openhikes

import android.database.sqlite.SQLiteFullException
import android.os.Looper
import androidx.hilt.work.HiltWorkerFactory
import androidx.test.core.app.ApplicationProvider
import app.openhikes.di.ApplicationScopeEntryPoint
import app.openhikes.testing.ApplicationScopeCloser
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.job
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The real application starts: its production Hilt graph builds, `onCreate` starts the widget
 * and watch collectors, and WorkManager gets Hilt's worker factory. Every other Robolectric test
 * runs on a plain or a Hilt test application, so this is the one that runs this startup.
 *
 * Nothing cancels the production application scope, so the test ends it itself before the
 * Android environment is reset, as journeys do in `ScopeClosingApplication`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = OpenHikesApplication::class)
class OpenHikesApplicationTest {
    private val application: OpenHikesApplication = ApplicationProvider.getApplicationContext()
    private val applicationScope =
        EntryPointAccessors.fromApplication(application, ApplicationScopeEntryPoint::class.java).applicationScope()

    @After
    fun endTheApplicationScope() {
        ApplicationScopeCloser { shadowOf(Looper.getMainLooper()).idle() }
            .apply { track(applicationScope) }
            .close()
    }

    /** See [WorkOnFullStorageTest] for what these settings do for a phone with no storage left. */
    @Test
    fun aFullPhoneDoesNotEndTheAppThroughWorkManager() {
        val refusal = IllegalStateException("The file system is in a bad state", SQLiteFullException())

        checkNotNull(application.workManagerConfiguration.initializationExceptionHandler).accept(refusal)
    }

    @Test
    fun startupBuildsTheProductionGraphAndStartsTheApplicationCollectors() {
        assertThat(application.workManagerConfiguration.workerFactory).isInstanceOf(HiltWorkerFactory::class.java)
        assertThat(applicationScope.coroutineContext.job.children.any()).isTrue()
    }
}
