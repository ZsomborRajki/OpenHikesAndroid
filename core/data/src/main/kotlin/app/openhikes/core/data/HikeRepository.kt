package app.openhikes.core.data

import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.CommunityImportOutcome
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.CommunityPhotoCopyResult
import app.openhikes.core.model.EditedLine
import app.openhikes.core.model.ExportedGpx
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.GpxTrackChooser
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeExportFormat
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeLocalState
import app.openhikes.core.model.HikeMapRoute
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.HikeTrailBreakdowns
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.LibraryHistory
import app.openhikes.core.model.LibraryLine
import app.openhikes.core.model.LibraryPhotoMatch
import app.openhikes.core.model.LibraryTotals
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEdit
import app.openhikes.core.model.RouteEditOutcome
import app.openhikes.core.model.RouteEditSources
import app.openhikes.core.model.RouteHeightSamples
import app.openhikes.core.model.RouteStyleUpdate
import app.openhikes.core.model.SharedHike
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailVersion
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkRecord
import java.io.File
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.Flow

/**
 * Read-only photo copy prepared for Android's share sheet in a share-cache folder of its own, so
 * [file] is already named [displayName] and the URI the app's `FileProvider` gives it ends in that
 * name. [mimeType] is the type the share intent hands it over with.
 *
 * [creditText] is the Wikimedia Commons credit (`PhotoCreditNotice.text`) a licensed copy goes out
 * with as the share's message, and `null` for every other picture, such as the hiker's own.
 */
data class PreparedSharePhoto(
    val file: File,
    val displayName: String,
    val mimeType: String,
    val creditText: String? = null
)

/** The saved hike and its process-local generation at the recording commit. */
data class FinalizedRecording(val hike: Hike, val generation: Long?)

/** A private GPX snapshot awaiting consent or the document picker. */
data class PreparedGpxSave(val fileName: String, val exceedsImportLimits: Boolean = false)

/**
 * A photo archive checked before the Save picker opens: its [fileName], and the [photoIds] of the
 * originals it will carry, which the write that follows the picker must still find.
 */
data class HikeArchiveSavePlan(val fileName: String, val photoIds: Set<String>)

/** A walk and its parent from the same library snapshot. */
data class WalkWithHike(val hike: Hike, val walk: HikeWalk)

/**
 * Main-safe repository owning the local hike library, GPX import/export, and route styling.
 */
@Suppress("TooManyFunctions")
interface HikeRepository {
    val hikes: Flow<List<HikeSummary>>

    val libraryLines: Flow<List<LibraryLine>>

    /**
     * Emits a fresh revision token whenever what [LibraryTotals] is summed from may have changed,
     * so its screen sums again even when distance, climb and walk count come out the same: what
     * [libraryOutingsInvalidation] follows, and the hikes' names, which its records carry.
     */
    val totalsInvalidation: Flow<Long>

    /**
     * Emits a fresh revision token whenever the library's outings may have changed, which is what
     * the History lists and Totals counts: a finished hike added or removed, its date, distance or
     * source, its route, or its walks. A write that changes no outing (a name, a color, auto-follow,
     * a trail breakdown) emits nothing. Its first value on collection is the library as it is, not
     * a change.
     */
    val libraryOutingsInvalidation: Flow<Long>

    /**
     * Every finished hike's [TrailVersion], again whenever one changes and whenever a hike is added or
     * deleted, whoever wrote it. Any other write (a photo, a place, a walk, heights, a color) emits nothing.
     */
    val trailVersions: Flow<Map<HikeId, TrailVersion>>

    fun observeHike(hikeId: HikeId): Flow<Hike?>

    /**
     * The hike's [Hike.displayTitle] alone, again on each rename, or `null` while the library holds
     * no such hike. Decodes no route, so a walk can follow its trail's name for hours.
     */
    fun observeDisplayTitle(hikeId: HikeId): Flow<String?>

    /** Positive evidence of the current line. False also when this process has observed no commit. */
    fun isCommittedRoute(hikeId: HikeId, revision: String): Boolean = false

    /** True when a more recent, committed route makes a delayed edit notification obsolete. */
    fun isRouteSuperseded(hikeId: HikeId, revision: String): Boolean = false

    /** An arrival may spend its evidence only on a current line with no write in progress. */
    fun mayStartOnRoute(hikeId: HikeId, revision: String): Boolean = !isRouteSuperseded(hikeId, revision)

    /**
     * The full route of one finished hike as the map draws the selected one, or `null` while the
     * library holds none for it. Only this hike is decoded, and only once for each change of its
     * route or its look, so a library of any size costs one route; [libraryLines] draw the others.
     */
    fun observeMapRoute(hikeId: HikeId): Flow<HikeMapRoute?>

    fun observeLocalState(hikeId: HikeId): Flow<HikeLocalState?>

    fun observeWalks(hikeId: HikeId): Flow<List<HikeWalk>>

    fun observeWalk(walkId: String): Flow<HikeWalk?>

    /** Null when either row is missing or the walk belongs to another hike. */
    fun observeWalkWithHike(hikeId: HikeId, walkId: String): Flow<WalkWithHike?>

    /**
     * Emits how many Wikimedia Commons photos a community import of [hikeId] still owes it, so
     * the saved hike can offer to finish the copy long after the preview that started it is gone.
     */
    fun observeMissingCommunityPhotoCount(hikeId: HikeId): Flow<Int>

    /**
     * Imports a GPX file through the bounded parse: one hike per track. A file holding several
     * tracks asks [chooser] which to keep first, and none keeps nothing; a file of one never asks.
     */
    suspend fun importGpxBytes(
        bytes: ByteArray,
        fileName: String? = null,
        chooser: GpxTrackChooser = GpxTrackChooser.EveryTrack
    ): GpxImportResult

    /** [importGpxBytes] for the document at [uriString]. */
    suspend fun importGpxUri(uriString: String, chooser: GpxTrackChooser = GpxTrackChooser.EveryTrack): GpxImportResult

    /**
     * Imports a file another app handed OpenHikes like [importGpxUri]. With [requireGpxFileName],
     * a document whose display name does not end in `.gpx` is refused as unreadable before any of
     * it is read: it arrived with a generic type that says nothing about GPX. A file holding several
     * tracks asks [chooser] which to keep, as an import from the library does.
     */
    suspend fun importIncomingGpxUri(
        uriString: String,
        requireGpxFileName: Boolean,
        chooser: GpxTrackChooser = GpxTrackChooser.EveryTrack
    ): GpxImportResult = importGpxUri(uriString, chooser)

    /**
     * The name the document at [uriString] is shown under, such as `day-3.gpx`, read from its
     * provider without opening its contents; `null` when it has none or cannot be asked.
     */
    suspend fun documentDisplayName(uriString: String): String? = null

    /** Prepares one private GPX snapshot, identified by the Save to Files request. */
    suspend fun prepareGpxSave(hikeId: HikeId, requestId: String): Result<PreparedGpxSave> =
        Result.failure(UnsupportedOperationException("Unused"))

    /** Copies and discards the prepared snapshot, or refuses an expired request. */
    suspend fun writePreparedGpxSave(requestId: String, uriString: String): Result<Unit> =
        Result.failure(UnsupportedOperationException("Unused"))

    suspend fun discardPreparedGpxSave(requestId: String) = Unit

    /** Best-effort cleanup for a picker result refused before opening it for writing. */
    suspend fun deleteEmptyExportDocument(uriString: String) = Unit

    suspend fun renameHike(hikeId: HikeId, draftTitle: String): Result<Unit>

    suspend fun updateRouteStyle(hikeId: HikeId, style: RouteStyleUpdate): Result<Unit>

    /**
     * Persists measured OSM surface and SAC difficulty breakdowns on [hikeId] only when its
     * current route revision still matches [expectedRouteRevision], dropping stale answers if
     * the route was edited while analysis ran.
     */
    suspend fun saveTrailBreakdowns(
        hikeId: HikeId,
        expectedRouteRevision: String,
        breakdowns: HikeTrailBreakdowns
    ): Result<Boolean>

    /**
     * Applies interpolated DEM heights from [samples] onto [hikeId] atomically only if the hike
     * is not currently recording, still lacks finite elevations, and still matches [samples].
     * Returns `true` when heights were persisted.
     */
    suspend fun fillHikeElevation(hikeId: HikeId, samples: RouteHeightSamples): Result<Boolean>

    suspend fun loadRouteEditSources(hikeId: HikeId): RouteEditSources?

    suspend fun applyRouteEdit(
        hikeId: HikeId,
        expectedCurrentRoute: List<RouteCoordinate>,
        edited: EditedLine
    ): RouteEditOutcome

    suspend fun revertRouteEdit(hikeId: HikeId, expectedCurrentRoute: List<RouteCoordinate>): RouteEditOutcome

    suspend fun markRouteChecksLooked(
        hikeId: HikeId,
        expectedCurrentRoute: List<RouteCoordinate>,
        expectedEdit: RouteEdit
    ): RouteEditOutcome

    /** Check the generation of the tap in the same writer as deletion and restore. */
    suspend fun setAutoFollowEnabled(
        hikeId: HikeId,
        enabled: Boolean,
        expectedGeneration: Long? = hikeGeneration(hikeId)
    ): Result<Unit>

    /** For a non-null checkpoint, [mayCommit] can veto the write inside its transaction just before commit. */
    suspend fun saveWalkInProgress(
        hikeId: HikeId,
        record: TrailWalkRecord?,
        mayCommit: (() -> Boolean)? = null
    ): Result<Unit>

    /** A later milestone belongs to the hike that began the walk, even across a route edit. */
    suspend fun updateWalkInProgress(record: TrailWalkRecord, expectedGeneration: Long?): Result<Unit> {
        val id = HikeId(record.hikeId)
        return saveWalkInProgress(id, record) { hikeGeneration(id) == expectedGeneration }
    }

    suspend fun getOpenWalksInProgress(): Result<List<TrailWalkRecord>>

    /**
     * Writes [record] into the trail's History if it covered enough to keep, and clears its own
     * checkpoint, never that of another walk on the same trail. Safe to repeat. A walk whose
     * [expectedGeneration] was deleted is over with no history entry or checkpoint to clear.
     */
    suspend fun finishWalk(
        record: TrailWalkRecord,
        endedAtEpochMillis: Long,
        reason: TrailWalkEndReason,
        expectedGeneration: Long? = hikeGeneration(HikeId(record.hikeId))
    ): Result<HikeWalk?>

    /**
     * Process-local identity of a hike across edits, initially zero. A deletion leaves null until a restore,
     * which gets a new generation even for an identical line. Repositories without a commit
     * history trust deletion callbacks and return null.
     */
    fun hikeGeneration(hikeId: HikeId): Long? = null

    suspend fun deleteHike(hikeId: HikeId): Result<Unit>

    suspend fun createOrClaimRecordingDraft(hikeId: HikeId, startedAtEpochMillis: Long, title: String): Result<Hike>

    suspend fun finalizeRecordingDraft(
        hikeId: HikeId,
        title: String,
        customName: String?,
        startedAtEpochMillis: Long,
        endedAtEpochMillis: Long,
        prepared: PreparedRecording
    ): Result<FinalizedRecording>

    suspend fun deleteRecordingDraft(hikeId: HikeId): Result<Unit>

    suspend fun deleteOwnedOrphanedRecordingDrafts(exceptHikeId: HikeId? = null): Result<Int>

    /**
     * Keeps a drawn trail as a hike, with [places] (the found places its line passes) written in the
     * same transaction, each once. [commonsPhotos], the Wikimedia Commons photos the line passes,
     * downloaded and pinned onto it, are then copied onto the new hike as *Add to My Hikes* copies a
     * curated trail's: credited, licensed, never mirrored to the device's photo library and never
     * offered for publishing. A photo that cannot be copied is left out; the hike is saved either way.
     *
     * [hikeId] is a new UUID, and the save fails if a hike in the library has it already. A caller
     * that chooses it can tell later whether the hike was written.
     */
    suspend fun saveDrawnTrail(
        title: String,
        distanceMeters: Double,
        route: List<RouteCoordinate>,
        madeOnEpochMillis: Long,
        places: List<TrailPoint> = emptyList(),
        commonsPhotos: List<CommonsTrailPhoto> = emptyList(),
        hikeId: HikeId = HikeId(UUID.randomUUID().toString())
    ): Result<Hike>

    /**
     * Keeps a hike someone shared by link as [hikeId], dated [dateEpochMillis], its line without
     * times. Answers `null`, with nothing written, when [hikeId] is already in the library.
     */
    suspend fun saveSharedHike(hike: SharedHike, hikeId: HikeId, dateEpochMillis: Long): Result<Hike?>

    /** Whether this version reached the library, including one the hiker has since deleted. */
    suspend fun hasStoredWatchWalk(hikeId: HikeId): Boolean

    /**
     * Keeps a hike recorded on a paired watch, its walk and its receipt in one transaction. The phone derives
     * [hikeId] from the walk id and the digest of the version sent, so a different version cannot
     * replace it. Answers `null`, with nothing written, when [hasStoredWatchWalk] is true,
     * so a walk the watch sends again is one hike. Starts, stops, or changes no recording, and is
     * not filed for Health Connect, which holds only hikes recorded on this device.
     */
    suspend fun saveWatchWalk(
        hikeId: HikeId,
        title: String,
        startedAtEpochMillis: Long,
        endedAtEpochMillis: Long,
        prepared: PreparedRecording
    ): Result<Hike?>

    suspend fun importCommunityTrail(
        listing: CommunityListing,
        route: List<RouteCoordinate>,
        commonsPhotos: List<CommonsTrailPhoto> = emptyList()
    ): Result<CommunityImportOutcome>

    /**
     * Copies the Commons photos a community import of [hikeId] still owes it, matched by stable
     * Commons id: a readable staged copy in [stagedPhotos] is used as is, and every other one is
     * downloaded again. Photos that already landed are never copied twice.
     */
    suspend fun retryCommunityPhotoImport(
        hikeId: HikeId,
        stagedPhotos: List<CommonsTrailPhoto> = emptyList()
    ): Result<CommunityPhotoCopyResult>

    suspend fun addPlace(hikeId: HikeId, place: TrailPoint): Result<Boolean>

    /**
     * Renames, re-kinds and re-describes one of the hiker's own places, and moves it to
     * [coordinate] when one is given, clearing a height measured at its old spot. Answers `false`,
     * with nothing written, for a place that is missing or not the hiker's to edit.
     */
    suspend fun editPlace(
        hikeId: HikeId,
        placeId: String,
        name: String,
        symbol: TrailPlaceSymbol?,
        note: String,
        coordinate: GeoCoordinate? = null
    ): Result<Boolean>

    suspend fun removePlace(hikeId: HikeId, placeId: String): Result<Unit>

    /**
     * Stores a picture as a photo of [hikeId] under [photoId], a UUID. A caller that chooses it can
     * tell later whether the picture is on the hike, and storing it again makes no second photo.
     */
    suspend fun addCameraPhoto(
        hikeId: HikeId,
        rawBytes: ByteArray,
        capturedAtEpochMillis: Long? = null,
        coordinate: GeoCoordinate? = null,
        placeId: String? = null,
        saveToSystemLibrary: Boolean = false,
        photoId: String = UUID.randomUUID().toString()
    ): Result<HikePhoto>

    /**
     * Stores a library picture as a photo of [hikeId], under [photoId] as in [addCameraPhoto]. One
     * the hike already holds under [assetLocalIdentifier] stays the photo it is, with its own id.
     */
    suspend fun addPickedPhoto(
        hikeId: HikeId,
        bytes: ByteArray,
        assetLocalIdentifier: String? = null,
        fallbackCoordinate: GeoCoordinate? = null,
        placeId: String? = null,
        photoId: String = UUID.randomUUID().toString()
    ): Result<HikePhoto>

    suspend fun addPickedPhotoUri(
        hikeId: HikeId,
        uriString: String,
        fallbackCoordinate: GeoCoordinate? = null,
        placeId: String? = null
    ): Result<HikePhoto>

    /**
     * Imports a user's photo-picker selection sequentially for [hikeId], reusing any route index
     * built for placement across pictures in the selection and revalidating it against fresh route
     * and walk fingerprints after each suspension. Stops before the next URI when [shouldContinue]
     * returns `false`.
     */
    suspend fun addPickedPhotoUris(
        hikeId: HikeId,
        uriStrings: List<String>,
        placeId: String? = null,
        fallbackCoordinate: suspend () -> GeoCoordinate? = { null },
        shouldContinue: () -> Boolean = { true }
    ): List<Result<HikePhoto>> {
        val results = ArrayList<Result<HikePhoto>>(uriStrings.size)
        for (uriString in uriStrings) {
            if (!shouldContinue()) break
            results.add(
                addPickedPhotoUri(
                    hikeId = hikeId,
                    uriString = uriString,
                    fallbackCoordinate = fallbackCoordinate(),
                    placeId = placeId
                )
            )
        }
        return results
    }

    suspend fun addDiscoveredPhoto(
        hikeId: HikeId,
        bytes: ByteArray,
        match: LibraryPhotoMatch,
        expectedPlanFingerprint: Long
    ): Result<HikePhoto?>

    suspend fun removePhoto(hikeId: HikeId, photoId: String): Result<Unit>

    suspend fun readPhotoBytes(photo: HikePhoto): ByteArray?

    suspend fun readPhotoThumbnailBytes(photo: HikePhoto): ByteArray?

    suspend fun hasPhotoFile(photo: HikePhoto): Boolean

    suspend fun prepareSharePhotoFile(
        hikeTitle: String,
        positionOneBased: Int,
        photo: HikePhoto
    ): Result<PreparedSharePhoto>

    /**
     * Checks, before the Save picker opens, that [hikeId]'s archive fits and carries every photo
     * original but [allowedMissingPhotoIds], naming the file and the originals it will carry.
     */
    suspend fun prepareHikeArchiveFileName(
        hikeId: HikeId,
        allowedMissingPhotoIds: Set<String> = emptySet()
    ): Result<HikeArchiveSavePlan> = Result.failure(UnsupportedOperationException("Unused"))

    /**
     * Writes [hikeId]'s archive to [uriString], refusing it, and leaving a file already there
     * untouched, when any original but [allowedMissingPhotoIds] is missing, including any of
     * [requiredPhotoIds] (a [HikeArchiveSavePlan]'s) whose photo has gone since.
     */
    suspend fun exportHikeArchiveToUri(
        hikeId: HikeId,
        uriString: String,
        allowedMissingPhotoIds: Set<String> = emptySet(),
        requiredPhotoIds: Set<String> = emptySet()
    ): Result<Unit>

    /**
     * Writes [hikeId] as [format] into the app's share cache, off the main thread, for Android's
     * share sheet to hand to another app, and sweeps the files earlier shares left there.
     */
    suspend fun prepareShareFile(
        hikeId: HikeId,
        format: HikeExportFormat,
        allowedMissingPhotoIds: Set<String> = emptySet()
    ): Result<PreparedShareFile>

    /** Discards a prepared hike share that has never been handed to another app. */
    suspend fun discardPreparedHikeShare(prepared: PreparedShareFile) = Unit

    /**
     * Writes [exported], a GPX file made without the library, into the share cache as
     * [prepareShareFile] writes a hike's: a recording kept unsaved on a launch that could not open
     * the library is shared this way ([RecordedHike.gpx]). Reads and writes nothing of the library.
     */
    suspend fun prepareGpxShareFile(exported: ExportedGpx): Result<PreparedShareFile> =
        Result.failure(UnsupportedOperationException("Unused"))

    suspend fun measurePhotoStorageBytes(): Long

    suspend fun reclaimOrphanedPhotos(): Result<Int>

    suspend fun saveCustomHikeOrder(orderedIds: List<HikeId>): Result<Unit>

    suspend fun clearCustomHikeOrder(): Result<Unit>

    suspend fun validateElevationMetrics(hikeIds: List<HikeId>): Result<Boolean>

    suspend fun computeLibraryTotals(asOfEpochMillis: Long, zoneId: ZoneId): Result<LibraryTotals>

    /**
     * The hiker's activities as of [asOfEpochMillis], newest first, a month to a section in
     * [zoneId]: exactly the outings [computeLibraryTotals] counts, read by the same sweep.
     */
    suspend fun computeLibraryHistory(asOfEpochMillis: Long, zoneId: ZoneId): Result<LibraryHistory>

    suspend fun seedFixtureIfConfigured(): HikeId?
}
