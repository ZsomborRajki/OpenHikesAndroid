package app.openhikes.wear

import android.app.Application
import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * WorkManager, which runs the background retry of a walk the phone has not stored, starts only
 * when the app asks for it, not at every start of the watch app's process (the tile and the
 * phone's pushes start it far more often than a walk waits), and only the system runs its jobs.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class WatchWalkRetryManifestTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun workManagerStartsOnDemandWithTheAppsOwnConfiguration() {
        val startup = context.packageManager.getProviderInfo(
            ComponentName(context, STARTUP_PROVIDER),
            PackageManager.GET_META_DATA
        )

        assertThat(startup.metaData?.keySet().orEmpty()).doesNotContain(WORK_MANAGER_INITIALIZER)
        assertThat(Configuration.Provider::class.java.isAssignableFrom(OpenHikesWatchApplication::class.java)).isTrue()
    }

    @Test
    fun onlyTheSystemRunsTheRetrysJobs() {
        val jobService = context.packageManager.getServiceInfo(ComponentName(context, JOB_SERVICE), 0)

        assertThat(jobService.permission).isEqualTo(BIND_JOB_SERVICE)
    }

    private companion object {
        const val STARTUP_PROVIDER = "androidx.startup.InitializationProvider"
        const val WORK_MANAGER_INITIALIZER = "androidx.work.WorkManagerInitializer"
        const val JOB_SERVICE = "androidx.work.impl.background.systemjob.SystemJobService"
        const val BIND_JOB_SERVICE = "android.permission.BIND_JOB_SERVICE"
    }
}
