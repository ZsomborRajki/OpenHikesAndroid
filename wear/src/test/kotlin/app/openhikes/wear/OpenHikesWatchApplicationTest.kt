package app.openhikes.wear

import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.wear.complication.WatchComplicationSync
import app.openhikes.wear.record.WatchRecorder
import app.openhikes.wear.surfaces.WatchSurfacesSync
import com.google.common.truth.Truth.assertThat
import java.lang.reflect.Modifier
import javax.inject.Inject
import org.junit.Test

/**
 * The app's process starting is not an ask to send the walks kept for the phone: the tile, the
 * phone's pushes, and the background retry start it far more often than a walk waits. Its start
 * reaches only the surfaces' and the complication's sync and the recorder, whose journal read sends nothing
 * (`TrailsViewModelTest` runs that start against the real sender), and never the walk sender.
 */
class OpenHikesWatchApplicationTest {
    @Test
    fun theProcessStartingReachesOnlyTheSurfacesAndTheRecorderNeverTheWalkSender() {
        val injected = OpenHikesWatchApplication::class.java.declaredFields
            .filter { it.isAnnotationPresent(Inject::class.java) && !Modifier.isStatic(it.modifiers) }
            .map { it.type }

        assertThat(injected).containsExactly(
            WatchSurfacesSync::class.java,
            WatchComplicationSync::class.java,
            WatchRecorder::class.java
        )
        assertThat(injected).doesNotContain(WatchWalkSender::class.java)
    }
}
