package app.openhikes.core.datastore

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeListSort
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
        assertThat(settings.mapStyleId).isEqualTo(MapStyleId.OPENHIKES)
        assertThat(settings.hikeListSort).isEqualTo(HikeListSort.NEWEST)
        assertThat(settings.routeColoring).isEqualTo(RouteColoring.ELEVATION)
        assertThat(settings.offlineCountriesExtraDetail).isTrue()
        assertThat(settings.offlineCountriesElevationData).isTrue()
        assertThat(settings.walkShareLayout).isEqualTo(WalkShareLayout.Standard)
        assertThat(settings.commonsPhotosEnabled).isTrue()
        assertThat(settings.motionAccessAsked).isFalse()
        assertThat(settings.motionDisclosureAcceptedVersion).isEqualTo(0)
        assertThat(settings.backgroundTrailTrackingEnabled).isFalse()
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
        firstSource.setDistanceUnit(DistanceUnit.IMPERIAL)
        firstSource.setMapStyleId("custom-topo")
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
        assertThat(reloaded.distanceUnit).isEqualTo(DistanceUnit.IMPERIAL)
        assertThat(reloaded.mapStyleId).isEqualTo("custom-topo")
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

    private fun createDataStore(scope: CoroutineScope, file: File): DataStore<UserPreferences> =
        DataStoreFactory.create(
            serializer = UserPreferencesSerializer,
            scope = scope,
            produceFile = { file }
        )
}
