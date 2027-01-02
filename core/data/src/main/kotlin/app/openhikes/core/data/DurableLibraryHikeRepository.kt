package app.openhikes.core.data

import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryUnavailableException
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.CommunityImportOutcome
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.GpxTrackChooser
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.SharedHike
import app.openhikes.core.model.TrailPoint
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The [HikeRepository] every screen and service uses: [LinkAwareHikeRepository] (and through it
 * [KeptTileAwareHikeRepository] and [HealthConnectAwareHikeRepository]), except that on a launch
 * whose library could not be opened ([LibraryStorage]) no hike is added to it.
 *
 * A hike imported from a GPX file or a hike archive, kept from a shared link, added from the
 * community trails, drawn in Trail Maker, or recorded on a paired watch would go into the temporary
 * stand-in and look saved, and be gone at the next launch without a word. So each of those is
 * refused before anything is read or written, and the screen that asked says it did not happen: a
 * GPX import fails with [GpxImportFailure.LIBRARY_UNAVAILABLE], the others with
 * [LibraryUnavailableException]; a watch walk stays on the watch, which offers it again later. A
 * recording never reaches this repository on such a launch: the recording engine keeps it in its
 * journal until a launch that can save it. A library restore is refused by its own repository.
 */
@Singleton
internal class DurableLibraryHikeRepository(
    private val library: HikeRepository,
    private val libraryStorage: LibraryStorage
) : HikeRepository by library {
    @Inject
    constructor(library: LinkAwareHikeRepository, libraryStorage: LibraryStorage) :
        this(library as HikeRepository, libraryStorage)

    override suspend fun importGpxBytes(
        bytes: ByteArray,
        fileName: String?,
        chooser: GpxTrackChooser
    ): GpxImportResult =
        if (libraryStorage.isDurable()) library.importGpxBytes(bytes, fileName, chooser) else importRefused

    override suspend fun importGpxUri(uriString: String, chooser: GpxTrackChooser): GpxImportResult =
        if (libraryStorage.isDurable()) library.importGpxUri(uriString, chooser) else importRefused

    override suspend fun importIncomingGpxUri(
        uriString: String,
        requireGpxFileName: Boolean,
        chooser: GpxTrackChooser
    ): GpxImportResult = if (libraryStorage.isDurable()) {
        library.importIncomingGpxUri(uriString, requireGpxFileName, chooser)
    } else {
        importRefused
    }

    override suspend fun saveDrawnTrail(
        title: String,
        distanceMeters: Double,
        route: List<RouteCoordinate>,
        madeOnEpochMillis: Long,
        places: List<TrailPoint>,
        commonsPhotos: List<CommonsTrailPhoto>,
        hikeId: HikeId
    ): Result<Hike> = if (libraryStorage.isDurable()) {
        library.saveDrawnTrail(title, distanceMeters, route, madeOnEpochMillis, places, commonsPhotos, hikeId)
    } else {
        Result.failure(LibraryUnavailableException())
    }

    override suspend fun saveSharedHike(hike: SharedHike, hikeId: HikeId, dateEpochMillis: Long): Result<Hike?> =
        if (libraryStorage.isDurable()) {
            library.saveSharedHike(hike, hikeId, dateEpochMillis)
        } else {
            Result.failure(LibraryUnavailableException())
        }

    override suspend fun saveWatchWalk(
        hikeId: HikeId,
        title: String,
        startedAtEpochMillis: Long,
        endedAtEpochMillis: Long,
        prepared: PreparedRecording
    ): Result<Hike?> = if (libraryStorage.isDurable()) {
        library.saveWatchWalk(hikeId, title, startedAtEpochMillis, endedAtEpochMillis, prepared)
    } else {
        Result.failure(LibraryUnavailableException())
    }

    override suspend fun importCommunityTrail(
        listing: CommunityListing,
        route: List<RouteCoordinate>,
        commonsPhotos: List<CommonsTrailPhoto>
    ): Result<CommunityImportOutcome> = if (libraryStorage.isDurable()) {
        library.importCommunityTrail(listing, route, commonsPhotos)
    } else {
        Result.failure(LibraryUnavailableException())
    }

    private companion object {
        val importRefused = GpxImportResult.Failure(GpxImportFailure.LIBRARY_UNAVAILABLE)
    }
}
