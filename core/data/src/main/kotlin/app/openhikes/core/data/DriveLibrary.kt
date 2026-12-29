package app.openhikes.core.data

import androidx.room.withTransaction
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.sync.DriveHikeCodec
import app.openhikes.core.database.OpenHikesDatabases
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.database.entity.HikeRevisionEntity
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailWalkRecord
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** The exact local version read before a network round trip. */
internal class LocalDriveHike(val id: String, val revision: HikeRevisionEntity?, val hike: ArchivedHike?) {
    val token: String get() = revision?.revision.orEmpty()
}

/**
 * The portable database is authoritative. Snapshot and commit use separate short transactions,
 * checking the revision again at commit. A save, edit, deletion or new walk during the request
 * can never be lost. All photo tables stay local. An incoming deletion leaves a hike with local
 * photos on this device, with the deletion checkpointed so it isn't sent back on the next launch.
 */
internal class DriveLibrary @Inject constructor(
    databases: OpenHikesDatabases,
    private val codec: DriveHikeCodec,
    private val effects: DriveLibraryEffects,
    private val controller: DriveWalks,
    private val changes: DriveLibraryChanges,
    @IoDispatcher io: CoroutineDispatcher,
    @DefaultDispatcher private val cpu: CoroutineDispatcher,
    private val routeCommits: TrailRouteCommits = TrailRouteCommits()
) {
    private val database = databases.portable
    private val localState = databases.local.hikeLocalStateDao()
    private val hikes = database.hikeDao()
    private val walks = database.hikeWalkDao()
    private val places = database.trailPointDao()
    private val photos = database.hikePhotoDao()
    private val revisions = database.hikeRevisionDao()
    private val repair = HikeLocalStateRepairer(hikes, localState, io, cpu)

    suspend fun read(id: String): LocalDriveHike {
        checkAvailable(id)
        val (revision, snapshot) = database.withTransaction {
            val row = hikes.getHikeById(id)
            if (row?.isRecording == true) throw DriveHikeBusy()
            if (row != null) revisions.track(id)
            revisions.get(id) to row?.let { snapshot(it) }
        }
        val record = snapshot?.let {
            withContext(cpu) {
                val archived = requireNotNull(it.toArchivedHikeOrNull(emptyMap())) { "Unreadable hike route" }
                codec.sanitized(archived)
            }
        }
        return LocalDriveHike(id, revision, record)
    }

    private suspend fun snapshot(row: HikeEntity) = LibraryHikeSnapshot(
        hike = row.copy(commonsPhotosAsked = false),
        routeChunks = hikes.getRouteChunks(row.id),
        originalRouteChunks = hikes.getOriginalRouteChunks(row.id),
        rawRouteChunks = hikes.getRawRouteChunks(row.id),
        places = places.getByHikeId(row.id),
        walks = walks.getByHikeId(row.id).sortedBy { it.id },
        photos = emptyList()
    )

    /** Commit the receipt with the rows, even for a deletion retained locally for photos. */
    suspend fun apply(
        before: LocalDriveHike,
        incoming: ArchivedHike?,
        token: String,
        receipt: (retained: Boolean) -> String
    ) {
        val id = HikeId(before.id)
        val rows = incoming?.let { withContext(cpu) { it.toRestoredRows(emptyMap()) } }
        checkAvailable(before.id)
        val transaction: suspend () -> Boolean = { storeDownload(before, incoming, rows, token, receipt) }
        val changedRoute = if (incoming?.route != before.hike?.route) rows?.route else null
        val followChanged = incoming != null && incoming.autoFollowEnabled != before.hike?.autoFollowEnabled
        // The controller can apply Follow and then lose its reply while switching
        // dispatchers on disconnect. Remember the write inside that handoff.
        var applied = false
        val commit: suspend () -> Boolean = {
            applied = when {
                changedRoute != null || rows == null -> routeCommits.write(
                    id,
                    route = { changedRoute },
                    removed = { it && rows == null },
                    afterRemoval = {
                        repair.deleteBestEffort(before.id)
                        effects.stopLinks(id)
                    },
                    transaction = transaction
                )
                // Route writes protect the transaction after acquiring the writer. With no
                // route change the Follow lock alone admits this write.
                followChanged -> withContext(NonCancellable) { transaction() }
                else -> transaction()
            }
            applied
        }
        val ordered: suspend () -> Boolean = {
            if (followChanged) {
                controller.commitFollow(id, incoming.autoFollowEnabled, commit)
            } else {
                commit()
            }
        }
        try {
            if (before.hike == null) ordered() else effects.applyChange(id, ordered)
        } finally {
            // Complete the effects outside the Follow and route writer locks. A
            // cancelled waiter that never entered the transaction owes nothing.
            if (applied) finishDownload(before, rows, changedRoute)
        }
    }

    private suspend fun finishDownload(
        before: LocalDriveHike,
        rows: RestoredHikeRows?,
        changedRoute: List<RouteCoordinate>?
    ) {
        withContext(NonCancellable) {
            if (rows == null) {
                notifyIfStillDeleted(HikeId(before.id))
            } else if (changedRoute != null) {
                refreshLocalState(before, rows, changedRoute)
            }
        }
    }

    private suspend fun notifyIfStillDeleted(id: HikeId) {
        if (routeCommits.generation(id) != null) return
        controller.onDeleted(id)
        effects.deleted(id)
    }

    private suspend fun storeDownload(
        before: LocalDriveHike,
        incoming: ArchivedHike?,
        rows: RestoredHikeRows?,
        token: String,
        receipt: (retained: Boolean) -> String
    ): Boolean = database.withTransaction {
        val existing = hikes.getHikeById(before.id)
        checkUnchanged(before, existing)
        val applied = if (rows == null) {
            if (photos.hasPhotos(before.id)) false else hikes.deleteHikeById(before.id) > 0
        } else {
            save(rows, existing, before.hike, checkNotNull(incoming))
            true
        }
        check(revisions.markApplied(before.id, token, receipt(!applied)) == 1)
        applied
    }

    private suspend fun checkAvailable(id: String) {
        val state = localState.getByHikeId(id)
        if (inUse(id) || state?.walkInProgressJson != null) throw DriveHikeBusy()
        // Start claims the ID before inserting its draft. Only a finished portable row proves
        // the claim stale if Stop committed but the separate device database write failed.
        if (state?.ownsRecordingDraft == true && hikes.getHikeById(id)?.isRecording != false) throw DriveHikeBusy()
    }

    private fun inUse(id: String) = controller.isActive(HikeId(id)) || changes.isEditing(HikeId(id))

    private suspend fun checkUnchanged(before: LocalDriveHike, existing: HikeEntity?) {
        // Publishing can update our own receipt between read and commit. Only the content
        // token and deletion flag track a change to the portable hike or its children.
        val current = revisions.get(before.id)
        val replaced = (existing == null) != (before.hike == null) ||
            current?.revision != before.revision?.revision ||
            current?.deleted != before.revision?.deleted
        if (existing?.isRecording == true || inUse(before.id) || replaced) {
            throw DriveHikeBusy()
        }
    }

    private suspend fun refreshLocalState(
        before: LocalDriveHike,
        rows: RestoredHikeRows,
        route: List<RouteCoordinate>
    ) {
        val id = HikeId(before.id)
        val revision = TrailWalkRecord.routeRevision(route)
        if (routeCommits.superseded(id, revision)) return
        val state = rows.localState
        repair.upsertElevationMetricsBestEffort(
            before.id,
            state.climbMeters,
            state.descentMeters,
            state.elevationRouteRevision
        )
        if (before.hike != null && !routeCommits.superseded(id, revision)) {
            controller.onRerouted(id, route)
            effects.rerouted(id, route)
        }
    }

    private suspend fun save(
        rows: RestoredHikeRows,
        existing: HikeEntity?,
        before: ArchivedHike?,
        incoming: ArchivedHike
    ) {
        val id = rows.hike.id
        val hike = rows.hike.copy(commonsPhotosAsked = existing?.commonsPhotosAsked ?: false)
        // UPDATE in place. INSERT OR REPLACE on the parent would cascade to every local photo.
        if (before?.route != incoming.route) {
            hikes.replaceHikeWithRoute(hike, rows.routeChunks)
        } else if (existing != hike) {
            check(hikes.updateHike(hike) == 1)
        }
        if (before?.originalRoute != incoming.originalRoute) {
            hikes.replaceOriginalRouteChunks(id, rows.originalRouteChunks)
        }
        if (before?.rawRoute != incoming.rawRoute) hikes.replaceRawRouteChunks(id, rows.rawRouteChunks)
        if (before?.places != incoming.places) replacePlaces(rows)
        if (before?.walks != incoming.walks) saveWalks(rows)
        revisions.track(id)
    }

    private suspend fun replacePlaces(rows: RestoredHikeRows) {
        val id = rows.hike.id
        val keep = rows.places.mapTo(hashSetOf()) { it.id }
        for (point in places.getByHikeId(id)) {
            if (point.id !in keep) photos.unfileFromPlace(id, point.id)
        }
        // Place and walk IDs are global keys. Never move a row from a different hike.
        for (point in rows.places) require(places.getById(point.id)?.hikeId.let { it == null || it == id })
        places.deleteByHikeId(id)
        places.insertAll(rows.places)
    }

    private suspend fun saveWalks(rows: RestoredHikeRows) {
        for (walk in rows.walks) {
            val existing = walks.getById(walk.id)
            require(existing == null || existing.hikeId == rows.hike.id)
            if (existing != walk) walks.insert(walk)
        }
    }
}

internal class DriveHikeBusy : IOException()
