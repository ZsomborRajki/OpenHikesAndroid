package app.openhikes.feature.trailmaker

import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.FakeTrailPointSource
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Job

/** A launch that cannot search for places or photos, for view model tests about everything else. */
internal fun dormantPlaceSources(): TrailMakerPlaceSources = TrailMakerPlaceSources(
    trailPointSource = FakeTrailPointSource(isAvailable = false),
    overlayState = TrailPlacesOverlayState(),
    cameraTracker = MapCameraTracker(),
    commonsPhotoSource = FakeCommonsPhotoSource().apply { searchesAreas = false },
    photoStaging = TemporaryPhotoStaging()
)

/**
 * [TrailDraftPhotoStaging] in a temporary directory of its own: each drawing a directory in it,
 * deleted when discarded, after cancelling any search still writing there: at once, or as soon as
 * a save still copying out of it ends.
 */
internal class TemporaryPhotoStaging : TrailDraftPhotoStaging {
    val root: File = Files.createTempDirectory("trail-draft-photos").toFile()
    val discarded = mutableListOf<File>()

    override suspend fun createDirectory(): File = Files.createTempDirectory(root.toPath(), "maker").toFile()

    override fun discard(directory: File, pending: Job?, save: Job?) {
        pending?.cancel()
        if (save == null) delete(directory) else save.invokeOnCompletion { delete(directory) }
    }

    private fun delete(directory: File) {
        directory.deleteRecursively()
        discarded.add(directory)
    }
}
