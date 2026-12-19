package app.openhikes.quicksettings

import android.app.PendingIntent
import android.content.Context
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesDatabases
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.database.di.DatabaseModule
import app.openhikes.core.location.KeptRecording
import app.openhikes.core.location.LocationPermissionStatus
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.TrackJournal
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.UninstallModules
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.time.Duration
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowTileService

/**
 * The tile's Stop on a launch that could not open the hike library: the recording ends, kept on
 * the device for a launch that can save it, and the tile opens the recording screen to say so,
 * since Stop from the shade otherwise saves without a word.
 */
@HiltAndroidTest
@UninstallModules(DatabaseModule::class)
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [36],
    application = JourneyApplication_Application::class,
    shadows = [HikeRecordingTileServiceTemporaryLibraryTest.LaunchCapturingShadowTileService::class]
)
class HikeRecordingTileServiceTemporaryLibraryTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    lateinit var hikeRepository: HikeRepository

    @Inject
    lateinit var locationFeed: FakeLocationFeed

    @Inject
    lateinit var clock: TestClock

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() {
        journalDir.deleteRecursively()
    }

    @Test
    fun stopFromTheTileKeepsTheHikeAndOpensTheRecordingScreenToSaySo(): Unit = runBlocking {
        locationFeed.setPermission(LocationPermissionStatus.GRANTED_FINE)
        val service = Robolectric.buildService(HikeRecordingTileService::class.java).create().get()
        val launches = Shadow.extract<LaunchCapturingShadowTileService>(service).launchedPendingIntents

        recordingController.start()
        emitFix(latitude = 47.71842)
        clock.advanceBy(Duration.ofSeconds(10))
        emitFix(latitude = 47.71900)
        service.idleUntil { recordingController.stats.value.pointCount >= 2 }
        val sessionId = checkNotNull(recordingController.state.value.sessionId)

        service.clickAndAwait()

        assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        assertThat(recordingController.state.value.keptRecording).isEqualTo(KeptRecording(sessionId))
        assertThat(launches.map { it.launchedCommand() }).containsExactly(QuickSettingsCommand.SHOW_KEPT_RECORDING)
        assertThat(service.qsTile.state).isEqualTo(Tile.STATE_INACTIVE)
        assertThat(hikeRepository.hikes.first()).isEmpty()
        assertThat(File(journalDir, TrackJournal.JOURNAL_FILE_NAME).exists()).isTrue()

        service.onStopListening()
    }

    private suspend fun emitFix(latitude: Double) {
        locationFeed.emitFix(
            LocationFix(
                latitude = latitude,
                longitude = 12.83177,
                timestampEpochMillis = clock.nowEpochMillis(),
                horizontalAccuracyMeters = 4.0,
                elevationMeters = 540.0,
                verticalAccuracyMeters = 3.0,
                speedMps = 1.4
            )
        )
    }

    private fun HikeRecordingTileService.clickAndAwait() {
        onClick()
        val clickJob = checkNotNull(lastClickJob)
        idleUntil { !clickJob.isActive }
    }

    private fun HikeRecordingTileService.idleUntil(condition: () -> Boolean) {
        val looper = Shadows.shadowOf(mainLooper)
        val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_TIMEOUT_SECONDS)
        while (!condition() && System.nanoTime() < deadlineNanos) {
            looper.idle()
        }
        looper.idle()
        assertThat(condition()).isTrue()
    }

    private fun PendingIntent.launchedCommand(): QuickSettingsCommand? = QuickSettingsCommand.fromWireValue(
        Shadows.shadowOf(this).savedIntent.getStringExtra(QuickSettingsCommandActivity.EXTRA_COMMAND)
    )

    /** Records the tile's [PendingIntent] launches, which an unbound Robolectric tile cannot make. */
    @Implements(TileService::class)
    class LaunchCapturingShadowTileService : ShadowTileService() {
        val launchedPendingIntents = mutableListOf<PendingIntent>()

        @Implementation(minSdk = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        fun startActivityAndCollapse(pendingIntent: PendingIntent) {
            launchedPendingIntents += pendingIntent
        }
    }

    /** The library as a launch that could not open it has it: in memory, and temporary. */
    @Module
    @InstallIn(SingletonComponent::class)
    object TemporaryLibraryModule {
        @Provides
        @Singleton
        fun provideDatabases(@ApplicationContext context: Context): OpenHikesDatabases =
            OpenHikesDatabases.inMemory(context)

        @Provides
        fun provideDatabase(databases: OpenHikesDatabases): OpenHikesDatabase = databases.portable

        @Provides
        fun provideLocalDatabase(databases: OpenHikesDatabases): OpenHikesLocalDatabase = databases.local

        @Provides
        fun provideLibraryStorage(): LibraryStorage = LibraryStorage { LibraryStorageState.TEMPORARY }
    }

    private companion object {
        const val WAIT_TIMEOUT_SECONDS = 5L
    }
}
