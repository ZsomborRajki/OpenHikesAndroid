package app.openhikes.core.datastore

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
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
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OpenHikesPreferencesDataSourceTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun emitsDefaultsOnEmptyDataStoreIncludingDefaultTrueFlags() = runTest {
        val dataStore = createDataStore(backgroundScope, tempFolder.newFile("prefs_defaults.pb"))
        val dataSource = OpenHikesPreferencesDataSource(dataStore)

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
        OpenHikesPreferencesDataSource(createDataStore(writerScope, file)).setNotificationsDeclined(true)
        writerScope.cancel()

        val reloaded = OpenHikesPreferencesDataSource(createDataStore(backgroundScope, file))
        assertThat(reloaded.userSettings.first().notificationsDeclined).isTrue()

        reloaded.setNotificationsDeclined(false)
        assertThat(reloaded.userSettings.first().notificationsDeclined).isFalse()
    }

    @Test
    fun whenBackgroundTrailTrackingWentOffIsStillKnownInTheNextProcess() = runTest {
        val file = tempFolder.newFile("prefs_tracking_off.pb")
        val writerScope = CoroutineScope(coroutineContext + Job())
        val writer = OpenHikesPreferencesDataSource(createDataStore(writerScope, file))
        writer.setBackgroundTrailTrackingEnabled(true, at = DeviceMoment(1_000L, bootCount = 3))
        assertThat(writer.userSettings.first().backgroundTrailTrackingOffAt).isNull()
        writer.setBackgroundTrailTrackingEnabled(false, at = DeviceMoment(9_000L, bootCount = 3))
        writerScope.cancel()

        val reloaded = OpenHikesPreferencesDataSource(createDataStore(backgroundScope, file)).userSettings.first()
        assertThat(reloaded.backgroundTrailTrackingEnabled).isFalse()
        assertThat(reloaded.backgroundTrailTrackingOffAt).isEqualTo(DeviceMoment(9_000L, bootCount = 3))
    }

    @Test
    fun aMapPickedBeforeThePhonesThemeWasKeptIsReadWithoutOne() = runTest {
        val dataStore = createDataStore(backgroundScope, tempFolder.newFile("prefs_map_style.pb"))
        dataStore.updateData { it.copy { mapStyleId = MapStyleId.OPENHIKES_TERRAIN_DARK } }
        val dataSource = OpenHikesPreferencesDataSource(dataStore)

        assertThat(dataSource.userSettings.first().mapStyleChoice)
            .isEqualTo(MapStyleChoice(MapStyleId.OPENHIKES_TERRAIN_DARK, pickedInDarkMode = null))

        dataSource.setMapStyleChoice(MapStyleChoice(MapStyleId.OPENHIKES_TERRAIN_DARK, pickedInDarkMode = true))
        assertThat(dataSource.userSettings.first().mapStyleChoice?.pickedInDarkMode).isTrue()
    }

    @Test
    fun distinguishesUnsetFromExplicitFalseOnDefaultTrueSettings() = runTest {
        val file = tempFolder.newFile("prefs_false.pb")
        val writerScope = CoroutineScope(coroutineContext + Job())
        val firstStore = createDataStore(writerScope, file)
        val firstSource = OpenHikesPreferencesDataSource(firstStore)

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
        firstSource.setBackgroundTrailTrackingEnabled(true, at = DeviceMoment(1_000L, bootCount = 3))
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
        val readerSource = OpenHikesPreferencesDataSource(readerStore)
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
        val dataSource = OpenHikesPreferencesDataSource(failingStore)

        val settings = dataSource.userSettings.first()

        // Every default stands in, except the consent that would send the hiker's line away.
        assertThat(settings).isEqualTo(UserSettings(commonsPhotosEnabled = false))
    }

    @Test
    fun productionHandlerRepairsMalformedFileWithCommonsDisabledAcrossReopenUntilOptIn() = runTest {
        val file = tempFolder.newFile("prefs_corrupt.pb").apply {
            writeBytes(byteArrayOf(0x00, 0x7F, 0xFF.toByte()))
        }

        // First read repairs the malformed file with Commons explicitly persisted as off.
        val firstJob = Job()
        val firstStore = DataStoreModule.createUserPreferencesDataStore(
            scope = CoroutineScope(coroutineContext + firstJob),
            produceFile = { file }
        )
        val firstSettings = OpenHikesPreferencesDataSource(firstStore).userSettings.first()
        assertThat(firstSettings).isEqualTo(UserSettings(commonsPhotosEnabled = false))
        val persistedAfterRepair = file.inputStream().use { UserPreferences.parseFrom(it) }
        assertThat(persistedAfterRepair).isEqualTo(UserPreferencesSerializer.unreadableRecoveryValue)
        assertThat(persistedAfterRepair.hasCommonsPhotosEnabled()).isTrue()
        assertThat(persistedAfterRepair.commonsPhotosEnabled).isFalse()
        firstJob.cancelAndJoin()

        // Reopening the repaired file keeps Commons off, including across unrelated edits.
        val reopenedJob = Job()
        val reopenedStore = DataStoreModule.createUserPreferencesDataStore(
            scope = CoroutineScope(coroutineContext + reopenedJob),
            produceFile = { file }
        )
        val reopenedSource = OpenHikesPreferencesDataSource(reopenedStore)
        assertThat(reopenedSource.userSettings.first()).isEqualTo(UserSettings(commonsPhotosEnabled = false))
        reopenedSource.setKeepScreenAwake(true)
        assertThat(reopenedSource.userSettings.first().commonsPhotosEnabled).isFalse()

        // An explicit later opt-in turns Commons back on and persists across reopen.
        reopenedSource.setCommonsPhotosEnabled(true)
        assertThat(reopenedSource.userSettings.first().commonsPhotosEnabled).isTrue()
        reopenedJob.cancelAndJoin()

        val optedInStore = DataStoreModule.createUserPreferencesDataStore(
            scope = backgroundScope,
            produceFile = { file }
        )
        val optedInSettings = OpenHikesPreferencesDataSource(optedInStore).userSettings.first()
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
            produceFile = { file }
        )
        val firstSource = OpenHikesPreferencesDataSource(firstStore)
        firstSource.setKeepScreenAwake(true)
        assertThat(firstSource.userSettings.first().commonsPhotosEnabled).isFalse()
        firstJob.cancelAndJoin()

        val reopenedStore = DataStoreModule.createUserPreferencesDataStore(
            scope = backgroundScope,
            produceFile = { file }
        )
        val reopened = OpenHikesPreferencesDataSource(reopenedStore).userSettings.first()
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
            produceFile = { freshFile }
        )
        assertThat(OpenHikesPreferencesDataSource(freshStore).userSettings.first()).isEqualTo(UserSettings())
        freshJob.cancelAndJoin()

        // Field 1 used to select Imperial. Field 2 still opts out of hiking routes.
        val legacyFile = tempFolder.newFile("prefs_legacy.pb").apply {
            writeBytes(byteArrayOf(0x08, 0x02, 0x10, 0x00))
        }
        val legacyStore = DataStoreModule.createUserPreferencesDataStore(
            scope = backgroundScope,
            produceFile = { legacyFile }
        )
        val legacySettings = OpenHikesPreferencesDataSource(legacyStore).userSettings.first()
        assertThat(legacySettings.commonsPhotosEnabled).isTrue()
        assertThat(legacySettings.distanceUnit).isEqualTo(DistanceUnit.METRIC)
        assertThat(legacySettings.showsHikingRoutes).isFalse()
    }

    private fun createDataStore(scope: CoroutineScope, file: File): DataStore<UserPreferences> =
        DataStoreFactory.create(
            serializer = UserPreferencesSerializer,
            scope = scope,
            produceFile = { file }
        )
}
