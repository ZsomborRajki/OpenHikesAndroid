package app.openhikes.core.data

import androidx.datastore.core.DataStoreFactory
import app.openhikes.core.datastore.MapViewpointDataSource
import app.openhikes.core.datastore.MapViewpointSerializer
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapViewpoint
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class MapViewpointRepositoryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun aFreshInstallHasNoViewpointToOpenOn() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val dataStore = DataStoreFactory.create(
            serializer = MapViewpointSerializer,
            scope = backgroundScope,
            produceFile = { tempFolder.newFile("viewpoint_empty.pb") }
        )

        assertThat(DataStoreMapViewpointRepository(MapViewpointDataSource(dataStore), dispatcher).lastViewpoint())
            .isNull()
    }

    @Test
    fun aSavedViewpointSurvivesTheStoreBeingReopened() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val file = tempFolder.newFile("viewpoint_saved.pb")
        val writerScope = CoroutineScope(coroutineContext + Job())
        val writer = repository(writerScope, file, dispatcher)
        val viewpoint = MapViewpoint(GeoCoordinate(latitude = 46.55, longitude = 11.35), zoom = 12.25)

        writer.saveViewpoint(viewpoint)
        writerScope.cancel()

        val reader = repository(backgroundScope, file, dispatcher)
        assertThat(reader.lastViewpoint()).isEqualTo(viewpoint)
    }

    private fun repository(scope: CoroutineScope, file: File, dispatcher: CoroutineDispatcher) =
        DataStoreMapViewpointRepository(
            MapViewpointDataSource(
                DataStoreFactory.create(serializer = MapViewpointSerializer, scope = scope, produceFile = { file })
            ),
            dispatcher
        )
}
