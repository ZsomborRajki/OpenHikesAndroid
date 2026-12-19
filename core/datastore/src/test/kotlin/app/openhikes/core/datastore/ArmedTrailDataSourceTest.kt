package app.openhikes.core.datastore

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import app.openhikes.core.model.ArmedTrail
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailArrivalFence
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ArmedTrailDataSourceTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val armed = ArmedTrail(
        hikeId = HikeId("ridge"),
        title = "Ridge Walk",
        routeRevision = "rev-7",
        fence = TrailArrivalFence(
            listOf(
                listOf(GeoCoordinate(47.0, 11.0), GeoCoordinate(47.01, 11.0)),
                listOf(GeoCoordinate(47.02, 11.01), GeoCoordinate(47.03, 11.02), GeoCoordinate(47.04, 11.02))
            )
        ),
        armedAtEpochMillis = 1_700_000_000_000L
    )

    @Test
    fun nothingIsArmedInAFreshStore() = runTest {
        val source = ArmedTrailDataSource(createDataStore(backgroundScope, tempFolder.newFile("armed_empty.pb")))

        assertThat(source.read()).isNull()
    }

    @Test
    fun anArmedTrailSurvivesTheProcessAndClearsToNothing() = runTest {
        val file = tempFolder.newFile("armed_trail.pb")
        val writerScope = CoroutineScope(coroutineContext + Job())
        ArmedTrailDataSource(createDataStore(writerScope, file)).write(armed)
        writerScope.cancel()

        val reloaded = ArmedTrailDataSource(createDataStore(backgroundScope, file))
        assertThat(reloaded.read()).isEqualTo(armed)

        reloaded.write(null)
        assertThat(reloaded.read()).isNull()
    }

    @Test
    fun whetherTheHikerWasSeenAwaySurvivesTheProcess() = runTest {
        val file = tempFolder.newFile("armed_seen_away.pb")
        val writerScope = CoroutineScope(coroutineContext + Job())
        ArmedTrailDataSource(createDataStore(writerScope, file)).write(armed.copy(seenAway = true))
        writerScope.cancel()

        val reloaded = ArmedTrailDataSource(createDataStore(backgroundScope, file))
        assertThat(reloaded.read()?.seenAway).isTrue()
    }

    @Test
    fun storedCoordinatesThatCannotBeATrailReadAsNothingArmed() = runTest {
        val dataStore = createDataStore(backgroundScope, tempFolder.newFile("armed_broken.pb"))
        dataStore.updateData {
            armedTrailPreferences {
                isArmed = true
                hikeId = "ridge"
                pieces += armedTrailPiece {
                    latitudes += listOf(47.0, 147.0)
                    longitudes += listOf(11.0, 11.0)
                }
            }
        }

        assertThat(ArmedTrailDataSource(dataStore).read()).isNull()
    }

    @Test(expected = CorruptionException::class)
    fun serializerThrowsCorruptionExceptionOnMalformedBytes() = runTest {
        ArmedTrailSerializer.readFrom(ByteArrayInputStream(byteArrayOf(0x00, 0x7F, 0xFF.toByte())))
    }

    private fun createDataStore(scope: CoroutineScope, file: File): DataStore<ArmedTrailPreferences> =
        DataStoreFactory.create(serializer = ArmedTrailSerializer, scope = scope, produceFile = { file })
}
