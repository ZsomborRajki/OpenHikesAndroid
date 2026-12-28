package app.openhikes.core.datastore

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import app.cash.turbine.test
import app.openhikes.core.datastore.di.DataStoreModule
import app.openhikes.core.model.DeviceMoment
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeListSort
import app.openhikes.core.model.MapStyleChoice
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WalkShareBoxStyle
import app.openhikes.core.model.WalkShareFormat
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkShareLineColor
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareStat
import app.openhikes.core.model.WalkShareWidget
import app.openhikes.core.model.WalkShareWidgetPlacement
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OpenHikesPreferencesDataSourceTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val clock = TestClock()

    @Test
    fun emitsDefaultsOnEmptyDataStoreIncludingDefaultTrueFlags() = runTest {
        val dataStore = createDataStore(backgroundScope, tempFolder.newFile("prefs_defaults.pb"))
        val dataSource = OpenHikesPreferencesDataSource(dataStore, clock)

        val settings = dataSource.userSettings.first()

        assertThat(settings).isEqualTo(UserSettings())
        assertThat(settings.showsHikingRoutes).isTrue()
        assertThat(settings.autoPauseEnabled).isTrue()
        assertThat(settings.hikeRemindersEnabled).isTrue()
        assertThat(settings.liveUpdatesEnabled).isTrue()
        assertThat(settings.keepScreenAwake).isFalse()
        assertThat(settings.autoSaveTilesEnabled).isFalse()
        assertThat(settings.savePhotosToLibrary).isFalse()
        assertThat(settings.distanceUnit).isEqualTo(DistanceUnit.METRIC)
        assertThat(settings.mapStyleChoice).isNull()
        assertThat(settings.hikeListSort).isEqualTo(HikeListSort.NEWEST)
        assertThat(settings.routeColoring).isEqualTo(RouteColoring.ELEVATION)
        assertThat(settings.offlineCountriesExtraDetail).isTrue()
        assertThat(settings.offlineCountriesElevationData).isTrue()
        assertThat(settings.walkShareLayout).isEqualTo(WalkShareLayout.Standard)
        assertThat(settings.commonsPhotosEnabled).isTrue()
        assertThat(settings.motionAccessAsked).isFalse()
        assertThat(settings.motionDisclosureAcceptedVersion).isEqualTo(0)
        assertThat(settings.notificationsDeclined).isFalse()
        assertThat(settings.backgroundTrailTrackingEnabled).isFalse()
        assertThat(settings.backgroundTrailTrackingOffAt).isNull()
    }

    @Test
    fun aNotificationQuestionTurnedDownIsStillKnownInTheNextProcess() = runTest {
        val file = tempFolder.newFile("prefs_notifications.pb")
        val writerScope = CoroutineScope(coroutineContext + Job())
        OpenHikesPreferencesDataSource(createDataStore(writerScope, file), clock).setNotificationsDeclined(true)
        writerScope.cancel()

        val reloaded = OpenHikesPreferencesDataSource(createDataStore(backgroundScope, file), clock)
        assertThat(reloaded.userSettings.first().notificationsDeclined).isTrue()

        reloaded.setNotificationsDeclined(false)
        assertThat(reloaded.userSettings.first().notificationsDeclined).isFalse()
    }

    @Test
    fun whenBackgroundTrailTrackingWentOffIsStillKnownInTheNextProcess() = runTest {
        val file = tempFolder.newFile("prefs_tracking_off.pb")
        val writerScope = CoroutineScope(coroutineContext + Job())
        val writer = OpenHikesPreferencesDataSource(createDataStore(writerScope, file), clock)
        // Off already: nothing was checked.
        writer.setBackgroundTrailTrackingEnabled(false)
        assertThat(writer.userSettings.first().backgroundTrailTrackingOffAt).isNull()
        writer.setBackgroundTrailTrackingEnabled(true)
        assertThat(writer.userSettings.first().backgroundTrailTrackingOffAt).isNull()
        clock.advanceBy(Duration.ofHours(2))
        val turnedOff = clock.moment()
        writer.setBackgroundTrailTrackingEnabled(false)
        // Turned off again while off: the moment that counts is the first.
        clock.advanceBy(Duration.ofHours(1))
        writer.setBackgroundTrailTrackingEnabled(false)
        writerScope.cancel()

        val reloaded = OpenHikesPreferencesDataSource(createDataStore(backgroundScope, file), clock)
        val settings = reloaded.userSettings.first()
        assertThat(settings.backgroundTrailTrackingEnabled).isFalse()
        assertThat(settings.backgroundTrailTrackingOffAt).isEqualTo(turnedOff)

        reloaded.setBackgroundTrailTrackingEnabled(true)
        assertThat(reloaded.userSettings.first().backgroundTrailTrackingOffAt).isNull()
    }

    @Test
    fun mapStyleChoiceKeepsTheThemeAtSelection() = runTest {
        val dataStore = createDataStore(backgroundScope, tempFolder.newFile("prefs_map_style.pb"))
        val dataSource = OpenHikesPreferencesDataSource(dataStore, clock)
        val lightPick = MapStyleChoice(MapStyleId.OPENHIKES_TERRAIN_DARK, pickedInDarkMode = false)
        dataSource.setMapStyleChoice(lightPick)
        assertThat(dataSource.userSettings.first().mapStyleChoice).isEqualTo(lightPick)

        dataSource.setMapStyleChoice(MapStyleChoice(MapStyleId.OPENHIKES_TERRAIN_DARK, pickedInDarkMode = true))
        assertThat(dataSource.userSettings.first().mapStyleChoice?.pickedInDarkMode).isTrue()
    }

    @Test
    fun distinguishesUnsetFromExplicitFalseOnDefaultTrueSettings() = runTest {
        val file = tempFolder.newFile("prefs_false.pb")
        val writerScope = CoroutineScope(coroutineContext + Job())
        val firstStore = createDataStore(writerScope, file)
        val firstSource = OpenHikesPreferencesDataSource(firstStore, clock)

        firstSource.setShowsHikingRoutes(false)
        firstSource.setAutoPauseEnabled(false)
        firstSource.setHikeRemindersEnabled(false)
        firstSource.setLiveUpdatesEnabled(false)
        firstSource.setKeepScreenAwake(true)
        firstSource.setAutoSaveTilesEnabled(true)
        firstSource.setSavePhotosToLibrary(true)
        firstSource.setMapStyleChoice(MapStyleChoice("custom-topo", pickedInDarkMode = false))
        firstSource.setHikeListSort(HikeListSort.HILLIEST)
        firstSource.setRouteColoring(RouteColoring.DIFFICULTY)
        firstSource.setOfflineCountriesExtraDetail(false)
        firstSource.setOfflineCountriesElevationData(false)
        firstSource.setCommonsPhotosEnabled(false)
        firstSource.setMotionAccessAsked(true)
        firstSource.setMotionDisclosureAccepted(2)
        firstSource.setBackgroundTrailTrackingEnabled(true)
        val customLayout = WalkShareLayout.Standard
            .copy(
                format = WalkShareFormat.SQUARE,
                routeStyle = WalkShareBoxStyle.CARD,
                lineColor = WalkShareLineColor.TRAIL,
                shownStats = listOf(WalkShareStat.DISTANCE, WalkShareStat.DESCENT),
                showsDate = false,
                hidden = setOf(WalkShareWidget.ROUTE)
            )
            .withPlacement(
                WalkShareWidget.STATS,
                WalkShareWidgetPlacement(center = WalkSharePoint(0.25, 0.75), scale = 1.3)
            )
        firstSource.setWalkShareLayout(customLayout)
        writerScope.cancel()

        val readerStore = createDataStore(backgroundScope, file)
        val readerSource = OpenHikesPreferencesDataSource(readerStore, clock)
        val reloaded = readerSource.userSettings.first()

        assertThat(reloaded.showsHikingRoutes).isFalse()
        assertThat(reloaded.autoPauseEnabled).isFalse()
        assertThat(reloaded.hikeRemindersEnabled).isFalse()
        assertThat(reloaded.liveUpdatesEnabled).isFalse()
        assertThat(reloaded.keepScreenAwake).isTrue()
        assertThat(reloaded.autoSaveTilesEnabled).isTrue()
        assertThat(reloaded.savePhotosToLibrary).isTrue()
        assertThat(reloaded.motionAccessAsked).isTrue()
        assertThat(reloaded.motionDisclosureAcceptedVersion).isEqualTo(2)
        assertThat(reloaded.commonsPhotosEnabled).isFalse()
        assertThat(reloaded.backgroundTrailTrackingEnabled).isTrue()
        assertThat(reloaded.mapStyleChoice).isEqualTo(MapStyleChoice("custom-topo", pickedInDarkMode = false))
        assertThat(reloaded.hikeListSort).isEqualTo(HikeListSort.HILLIEST)
        assertThat(reloaded.routeColoring).isEqualTo(RouteColoring.DIFFICULTY)
        assertThat(reloaded.offlineCountriesExtraDetail).isFalse()
        assertThat(reloaded.offlineCountriesElevationData).isFalse()
        assertThat(reloaded.walkShareLayout).isEqualTo(customLayout)
    }

    @Test(expected = CorruptionException::class)
    fun serializerThrowsCorruptionExceptionOnMalformedBytes() = runTest {
        UserPreferencesSerializer.readFrom(ByteArrayInputStream(byteArrayOf(0x00, 0x7F, 0xFF.toByte())))
    }

    @Test
    fun fallsBackToDefaultSettingsWhenDataStoreReadThrowsIoException() = runTest {
        val failingStore = object : DataStore<UserPreferences> {
            override val data: Flow<UserPreferences> = flow {
                throw IOException("Simulated disk read error")
            }

            override suspend fun updateData(
                transform: suspend (t: UserPreferences) -> UserPreferences
            ): UserPreferences = throw IOException("Simulated disk write error")
        }
        val dataSource = OpenHikesPreferencesDataSource(failingStore, clock)

        assertThat(runCatching { dataSource.trackingSettings.first() }.exceptionOrNull())
            .isInstanceOf(IOException::class.java)
        val settings = dataSource.userSettings.first()

        // Every default stands in, except the consent that would send the hiker's line away. Background
        // Trail Tracking may have been on until now.
        assertThat(settings)
            .isEqualTo(UserSettings(commonsPhotosEnabled = false, backgroundTrailTrackingOffAt = clock.moment()))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun originalObserverSeesOptInAfterReadFailureAndKeepsObserving() = runTest {
        val store = createDataStore(backgroundScope, tempFolder.newFile("prefs_retry.pb"))
        store.updateData { it.copy { commonsPhotosEnabled = false } }
        var firstRead = true
        val source = store.sourceBeforeRead {
            if (firstRead) {
                firstRead = false
                throw IOException("Temporary read failure")
            }
        }

        source.userSettings.test {
            assertThat(awaitItem().commonsPhotosEnabled).isFalse()
            source.setCommonsPhotosEnabled(true)
            advanceTimeBy(1_000)
            runCurrent()
            val recovered = awaitItem()
            assertThat(recovered.commonsPhotosEnabled).isTrue()
            assertThat(recovered).isEqualTo(source.userSettings.first())

            source.setCommonsPhotosEnabled(false)
            assertThat(awaitItem().commonsPhotosEnabled).isFalse()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aSecondOutageOnOneObserverGetsANewFallbackAndRestartsAtOneSecond() = runTest {
        val store = createDataStore(backgroundScope, tempFolder.newFile("prefs_twice.pb"))
        val optedIn = userPreferences { commonsPhotosEnabled = true }
        var reads = 0
        val failingStore = object : DataStore<UserPreferences> by store {
            override val data = flow {
                reads++
                if (reads >= 3) emit(optedIn)
                if (reads <= 3) throw IOException("Storage unavailable")
            }
        }

        OpenHikesPreferencesDataSource(failingStore, clock).userSettings.test {
            assertThat(awaitItem().commonsPhotosEnabled).isFalse()
            clock.advanceBy(Duration.ofSeconds(3))
            advanceTimeBy(3_000)
            expectNoEvents()
            runCurrent()
            assertThat(awaitItem().commonsPhotosEnabled).isTrue()
            assertThat(awaitItem()).isEqualTo(
                UserSettings(commonsPhotosEnabled = false, backgroundTrailTrackingOffAt = clock.moment())
            )
            advanceTimeBy(1_000)
            assertThat(reads).isEqualTo(3)
            runCurrent()
            assertThat(reads).isEqualTo(4)
            assertThat(awaitItem().commonsPhotosEnabled).isTrue()
            awaitComplete()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun persistentReadFailureBacksOffAndKeepsOneConservativeFallbackUntilCancelled() = runTest {
        val store = createDataStore(backgroundScope, tempFolder.newFile("prefs_unreadable.pb"))
        var reads = 0
        val source = store.sourceBeforeRead {
            reads++
            throw IOException("Persistent read failure")
        }

        source.userSettings.test {
            assertThat(awaitItem().commonsPhotosEnabled).isFalse()
            clock.advanceBy(Duration.ofMinutes(2))
            advanceTimeBy(120_000)
            // Reads at 0, 1, 3, 7, 15, 31, 61 and 91 seconds.
            assertThat(reads).isEqualTo(8)
            expectNoEvents()
            cancelAndIgnoreRemainingEvents()
        }
        advanceTimeBy(60_000)
        assertThat(reads).isEqualTo(8)
    }

    @Test(expected = IllegalStateException::class)
    fun unexpectedReadFailurePropagates() = runTest {
        val store = createDataStore(backgroundScope, tempFolder.newFile("prefs_error.pb"))
        store.sourceBeforeRead { error("Unexpected failure") }.userSettings.first()
    }

    private fun DataStore<UserPreferences>.sourceBeforeRead(beforeRead: () -> Unit): OpenHikesPreferencesDataSource {
        val store = object : DataStore<UserPreferences> by this {
            override val data = this@sourceBeforeRead.data.onStart { beforeRead() }
        }
        return OpenHikesPreferencesDataSource(store, clock)
    }

    @Test
    fun productionHandlerRepairsMalformedFileWithCommonsDisabledAcrossReopenUntilOptIn() = runTest {
        val repairedAt = clock.moment()
        val file = tempFolder.newFile("prefs_corrupt.pb").apply {
            writeBytes(byteArrayOf(0x00, 0x7F, 0xFF.toByte()))
        }

        // First read repairs the malformed file with Commons explicitly persisted as off.
        val firstJob = Job()
        val firstStore = DataStoreModule.createUserPreferencesDataStore(
            scope = CoroutineScope(coroutineContext + firstJob),
            clock = clock,
            produceFile = { file }
        )
        val firstSettings = OpenHikesPreferencesDataSource(firstStore, clock).userSettings.first()
        assertThat(firstSettings)
            .isEqualTo(UserSettings(commonsPhotosEnabled = false, backgroundTrailTrackingOffAt = repairedAt))
        val persistedAfterRepair = file.inputStream().use { UserPreferences.parseFrom(it) }
        assertThat(persistedAfterRepair).isEqualTo(UserPreferencesSerializer.unreadableRecoveryValue(clock))
        assertThat(persistedAfterRepair.hasCommonsPhotosEnabled()).isTrue()
        assertThat(persistedAfterRepair.commonsPhotosEnabled).isFalse()
        firstJob.cancelAndJoin()
        clock.advanceBy(Duration.ofHours(3))

        // Reopening the repaired file keeps Commons off, including across unrelated edits, and that
        // Background Trail Tracking may have been on until the repair.
        val reopenedJob = Job()
        val reopenedStore = DataStoreModule.createUserPreferencesDataStore(
            scope = CoroutineScope(coroutineContext + reopenedJob),
            clock = clock,
            produceFile = { file }
        )
        val reopenedSource = OpenHikesPreferencesDataSource(reopenedStore, clock)
        assertThat(reopenedSource.userSettings.first())
            .isEqualTo(UserSettings(commonsPhotosEnabled = false, backgroundTrailTrackingOffAt = repairedAt))
        reopenedSource.setKeepScreenAwake(true)
        assertThat(reopenedSource.userSettings.first().commonsPhotosEnabled).isFalse()

        // An explicit later opt-in turns Commons back on and persists across reopen.
        reopenedSource.setCommonsPhotosEnabled(true)
        assertThat(reopenedSource.userSettings.first().commonsPhotosEnabled).isTrue()
        reopenedJob.cancelAndJoin()

        val optedInStore = DataStoreModule.createUserPreferencesDataStore(
            scope = backgroundScope,
            clock = clock,
            produceFile = { file }
        )
        val optedInSettings = OpenHikesPreferencesDataSource(optedInStore, clock).userSettings.first()
        assertThat(optedInSettings.commonsPhotosEnabled).isTrue()
        assertThat(optedInSettings.keepScreenAwake).isTrue()
    }

    @Test
    fun productionHandlerKeepsCommonsDisabledWhenUnrelatedWriteTriggersRepair() = runTest {
        val file = tempFolder.newFile("prefs_corrupt_write_first.pb").apply {
            writeBytes(byteArrayOf(0x00, 0x7F, 0xFF.toByte()))
        }
        val firstJob = Job()
        val firstStore = DataStoreModule.createUserPreferencesDataStore(
            scope = CoroutineScope(coroutineContext + firstJob),
            clock = clock,
            produceFile = { file }
        )
        val firstSource = OpenHikesPreferencesDataSource(firstStore, clock)
        firstSource.setKeepScreenAwake(true)
        assertThat(firstSource.userSettings.first().commonsPhotosEnabled).isFalse()
        firstJob.cancelAndJoin()

        val reopenedStore = DataStoreModule.createUserPreferencesDataStore(
            scope = backgroundScope,
            clock = clock,
            produceFile = { file }
        )
        val reopened = OpenHikesPreferencesDataSource(reopenedStore, clock).userSettings.first()
        assertThat(reopened.commonsPhotosEnabled).isFalse()
        assertThat(reopened.keepScreenAwake).isTrue()
    }

    @Test
    fun productionDataStorePreservesFreshInstallAndLegacyCommonsDefault() = runTest {
        val freshFile = File(tempFolder.root, "prefs_fresh.pb")
        assertThat(freshFile.exists()).isFalse()
        val freshJob = Job()
        val freshStore = DataStoreModule.createUserPreferencesDataStore(
            scope = CoroutineScope(coroutineContext + freshJob),
            clock = clock,
            produceFile = { freshFile }
        )
        assertThat(OpenHikesPreferencesDataSource(freshStore, clock).userSettings.first()).isEqualTo(UserSettings())
        freshJob.cancelAndJoin()

        // Field 1 used to select Imperial. Field 2 still opts out of hiking routes.
        val legacyFile = tempFolder.newFile("prefs_legacy.pb").apply {
            writeBytes(byteArrayOf(0x08, 0x02, 0x10, 0x00))
        }
        val legacyStore = DataStoreModule.createUserPreferencesDataStore(
            scope = backgroundScope,
            clock = clock,
            produceFile = { legacyFile }
        )
        val legacySettings = OpenHikesPreferencesDataSource(legacyStore, clock).userSettings.first()
        assertThat(legacySettings.commonsPhotosEnabled).isTrue()
        assertThat(legacySettings.distanceUnit).isEqualTo(DistanceUnit.METRIC)
        assertThat(legacySettings.showsHikingRoutes).isFalse()
    }

    private fun TestClock.moment() = DeviceMoment(monotonicMillis(), bootCount())

    private fun createDataStore(scope: CoroutineScope, file: File): DataStore<UserPreferences> =
        DataStoreFactory.create(
            serializer = UserPreferencesSerializer,
            scope = scope,
            produceFile = { file }
        )
}
