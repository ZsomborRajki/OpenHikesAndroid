package app.openhikes.core.data

import android.database.SQLException
import androidx.room.withTransaction
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.RouteBlobCodec
import app.openhikes.core.database.dao.HikeDao
import app.openhikes.core.database.dao.HikeWalkDao
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.database.entity.HikeOriginalRouteChunkEntity
import app.openhikes.core.database.entity.HikeRawRouteChunkEntity
import app.openhikes.core.database.entity.HikeRouteChunkEntity
import app.openhikes.core.database.entity.HikeWalkEntity
import app.openhikes.core.model.EditedLine
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEdit
import app.openhikes.core.model.RouteEditOutcome
import app.openhikes.core.model.RouteEditRefusal
import app.openhikes.core.model.RouteEditSources
import app.openhikes.core.model.RouteElevationRevision
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.model.isSameLineAs
import app.openhikes.core.model.lacksHeightsOf
import app.openhikes.core.model.withHeightsOf
import java.io.IOException
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * Owns atomic route-edit persistence and revert against the portable hike database while
 * keeping original route geometry isolated in `hike_original_route_chunks` and invalidating
 * device-local cached climb/descent metrics.
 */
@Suppress("LongParameterList")
internal class RouteEditStore(
    private val routeCommits: TrailRouteCommits,
    private val database: OpenHikesDatabase,
    private val hikeDao: HikeDao,
    private val hikeWalkDao: HikeWalkDao,
    private val localStateRepairer: HikeLocalStateRepairer,
    private val shouldFailFirstSave: () -> Boolean,
    private val ioDispatcher: CoroutineDispatcher,
    private val defaultDispatcher: CoroutineDispatcher
) {
    private val json = Json {
        ignoreUnknownKeys = true
        allowSpecialFloatingPointValues = true
    }

    /**
     * The rows are read in one transaction: a record read before another save and a line read after it
     * would open the editor on ground the record's cuts were never measured along.
     */
    suspend fun loadRouteEditSources(hikeId: HikeId): RouteEditSources? = withContext(ioDispatcher) {
        val rows = database.withTransaction { readSourceRows(hikeId.value) } ?: return@withContext null
        withContext(defaultDispatcher) { RouteEditEntityMapper.sourcesFrom(rows) }
    }

    /** Has to be called inside a transaction. */
    private suspend fun readSourceRows(hikeId: String): SourceRows? {
        val hike = hikeDao.getHikeById(hikeId) ?: return null
        val edit = decodeRouteEditOrNull(hike.routeEditJson)
        return SourceRows(
            hike = hike,
            edit = edit,
            current = hikeDao.getRouteChunks(hikeId),
            original = if (edit?.original != null) hikeDao.getOriginalRouteChunks(hikeId) else emptyList(),
            raw = if (edit?.assembly != null) hikeDao.getRawRouteChunks(hikeId) else emptyList()
        )
    }

    suspend fun applyRouteEdit(
        hikeId: HikeId,
        expectedCurrentRoute: List<RouteCoordinate>,
        edited: EditedLine
    ): RouteEditOutcome = withContext(ioDispatcher) {
        if (edited.route.size <= 1 || shouldFailFirstSave()) {
            return@withContext RouteEditOutcome.Refused(RouteEditRefusal.NOT_SAVED)
        }

        val prepared = prepareEdit(hikeId.value, edited)
        runOutcomeCatching {
            val (outcome, savedStats) = routeCommits.writeRoute(database, hikeId) {
                commitRouteEditInTransaction(hikeId.value, expectedCurrentRoute, prepared)
            }
            if (outcome is RouteEditOutcome.Saved && savedStats != null) {
                invalidateLocalElevationCache(
                    hikeId = hikeId.value,
                    climbMeters = savedStats.elevationGainMeters,
                    descentMeters = savedStats.elevationLossMeters,
                    elevationRevision = RouteElevationRevision.of(outcome.route)
                )
            }
            outcome
        }
    }

    /** An edited line with its figures and stored chunks, worked out off the main thread. */
    private class PreparedEdit(
        val edited: EditedLine,
        val stats: HikeRouteStatistics,
        val chunks: List<HikeRouteChunkEntity>
    )

    private suspend fun prepareEdit(hikeId: String, edited: EditedLine): PreparedEdit = withContext(defaultDispatcher) {
        PreparedEdit(
            edited = edited,
            stats = HikeRouteStatistics.from(edited.lengthMeters, edited.route),
            chunks = encodeRouteChunks(hikeId, edited.route)
        )
    }

    /**
     * [prepared] with the heights the stored line has and the edit was made without. Read inside the
     * transaction that writes it, so heights filled in up to the last moment are not written over.
     */
    private suspend fun keepingStoredHeights(
        hikeId: String,
        currentRoute: List<RouteCoordinate>,
        prepared: PreparedEdit
    ): PreparedEdit {
        val rows = if (prepared.edited.lacksHeightsOf(currentRoute)) readSourceRows(hikeId) else null
        if (rows == null) return prepared
        val landing = withContext(defaultDispatcher) {
            prepared.edited.withHeightsOf(RouteEditEntityMapper.sourcesFrom(rows))
        }
        return if (landing == prepared.edited) prepared else prepareEdit(hikeId, landing)
    }

    private suspend fun commitRouteEditInTransaction(
        hikeId: String,
        expectedCurrentRoute: List<RouteCoordinate>,
        prepared: PreparedEdit
    ): Pair<RouteEditOutcome, HikeRouteStatistics?> {
        val hike = hikeDao.getHikeById(hikeId)
        val currentChunks = if (hike != null) hikeDao.getRouteChunks(hikeId) else emptyList()
        val currentRoute = if (hike != null) RouteEditEntityMapper.decodeRouteChunks(currentChunks) else emptyList()
        if (hike == null || !expectedCurrentRoute.isSameLineAs(currentRoute)) {
            return RouteEditOutcome.Refused(RouteEditRefusal.LINE_CHANGED) to null
        }
        val rawEdit = hike.routeEditJson
        val decoded = decodeRouteEditOrNull(rawEdit)
        return if (rawEdit != null && decoded == null) {
            RouteEditOutcome.Refused(RouteEditRefusal.NOT_HERE_YET) to null
        } else {
            writeEditedHikeInTransaction(hike, currentRoute, currentChunks, decoded, prepared)
        }
    }

    private suspend fun writeEditedHikeInTransaction(
        hike: HikeEntity,
        currentRoute: List<RouteCoordinate>,
        currentChunks: List<HikeRouteChunkEntity>,
        decoded: RouteEdit?,
        prepared: PreparedEdit
    ): Pair<RouteEditOutcome, HikeRouteStatistics?> {
        val baseEdit = when {
            decoded == null -> RouteEdit()
            !decoded.describes(currentRoute) -> decoded.rebased
            else -> decoded
        }
        val landing = keepingStoredHeights(hike.id, currentRoute, prepared)
        val edited = landing.edited
        val recordedWalkEntity = hikeWalkDao.getByHikeId(hike.id)
            .firstOrNull { it.endReasonId == TrailWalkEndReason.RECORDED.storedId }
        val original = baseEdit.original ?: RouteEdit.Original(
            distanceMeters = hike.distanceMeters,
            dateEpochMillis = hike.dateEpochMillis,
            durationSeconds = hike.durationSeconds,
            recordedWalk = recordedWalkEntity?.let { RouteEdit.RecordedWalk.from(it.toDomain()) },
            notOnFoot = baseEdit.notOnFoot
        )
        val updatedHike = RouteEditEntityMapper.updatedHike(hike, baseEdit, original, edited, landing.stats, json)
        val updatedWalk = recordedWalkEntity?.let {
            RouteEditEntityMapper.updateRecordedWalk(it, edited, original, json)
        }
        if (baseEdit.original == null) {
            hikeDao.replaceOriginalRouteChunks(
                hike.id,
                RouteEditEntityMapper.copyAsOriginalChunks(hike.id, currentChunks)
            )
        }
        val updated = hikeDao.updateExistingHikeWithRoute(updatedHike, landing.chunks)
        if (updated && updatedWalk != null) hikeWalkDao.insert(updatedWalk)
        return if (updated) {
            RouteEditOutcome.Saved(edited.route) to landing.stats
        } else {
            RouteEditOutcome.Refused(RouteEditRefusal.LINE_CHANGED) to null
        }
    }

    suspend fun revertRouteEdit(hikeId: HikeId, expectedCurrentRoute: List<RouteCoordinate>): RouteEditOutcome =
        withContext(ioDispatcher) {
            if (shouldFailFirstSave()) return@withContext RouteEditOutcome.Refused(RouteEditRefusal.NOT_SAVED)

            runOutcomeCatching {
                val (outcome, restoredStats) = routeCommits.writeRoute(database, hikeId) {
                    commitRouteRevertInTransaction(hikeId.value, expectedCurrentRoute)
                }
                if (outcome is RouteEditOutcome.Saved && restoredStats != null) {
                    invalidateLocalElevationCache(
                        hikeId = hikeId.value,
                        climbMeters = restoredStats.elevationGainMeters,
                        descentMeters = restoredStats.elevationLossMeters,
                        elevationRevision = RouteElevationRevision.of(outcome.route)
                    )
                }
                outcome
            }
        }

    private suspend fun commitRouteRevertInTransaction(
        hikeId: String,
        expectedCurrentRoute: List<RouteCoordinate>
    ): Pair<RouteEditOutcome, HikeRouteStatistics?> {
        val hike = hikeDao.getHikeById(hikeId)
        val currentRoute = if (hike != null) {
            RouteEditEntityMapper.decodeRouteChunks(hikeDao.getRouteChunks(hikeId))
        } else {
            emptyList()
        }
        if (hike == null || !expectedCurrentRoute.isSameLineAs(currentRoute)) {
            return RouteEditOutcome.Refused(RouteEditRefusal.LINE_CHANGED) to null
        }
        val edit = decodeRouteEditOrNull(hike.routeEditJson)
        val original = edit?.original?.takeIf { edit.describes(currentRoute) }
        val originalChunks = if (original != null) hikeDao.getOriginalRouteChunks(hikeId) else emptyList()
        val originalRoute = if (original != null) {
            RouteEditEntityMapper.decodeOriginalChunks(originalChunks)
        } else {
            emptyList()
        }
        return if (original == null || originalRoute.size <= 1) {
            RouteEditOutcome.Refused(RouteEditRefusal.NO_ORIGINAL) to null
        } else {
            writeRevertedHikeInTransaction(hike, edit, original, originalRoute, originalChunks)
        }
    }

    private suspend fun writeRevertedHikeInTransaction(
        hike: HikeEntity,
        previousEdit: RouteEdit,
        original: RouteEdit.Original,
        originalRoute: List<RouteCoordinate>,
        originalChunks: List<HikeOriginalRouteChunkEntity>
    ): Pair<RouteEditOutcome, HikeRouteStatistics?> {
        val restoredEdit = RouteEdit(
            assembly = previousEdit.assembly?.asSaved,
            notOnFoot = original.notOnFoot?.copy(isChecked = true),
            lineRevision = TrailWalkRecord.routeRevision(originalRoute)
        )
        val restoredStats = HikeRouteStatistics.from(original.distanceMeters, originalRoute)
        val restoredHike = hike.copy(
            distanceMeters = original.distanceMeters,
            durationSeconds = original.durationSeconds ?: restoredStats.durationSeconds,
            dateEpochMillis = original.dateEpochMillis,
            routePointCount = originalRoute.size,
            routeEditJson = if (restoredEdit.isEmpty) null else json.encodeToString(restoredEdit),
            surfaceMetersJson = null,
            difficultyMetersJson = null
        )
        val recordedWalkEntity = hikeWalkDao.getByHikeId(hike.id)
            .firstOrNull { it.endReasonId == TrailWalkEndReason.RECORDED.storedId }
        val restoredWalk = recordedWalkEntity?.let { walk ->
            original.recordedWalk?.let { savedWalk -> RouteEditEntityMapper.restoreRecordedWalk(walk, savedWalk, json) }
        }
        val restoredChunks = originalChunks.map { chunk ->
            HikeRouteChunkEntity(hikeId = hike.id, chunkIndex = chunk.chunkIndex, chunkBlob = chunk.chunkBlob)
        }
        val updated = hikeDao.updateExistingHikeWithRoute(restoredHike, restoredChunks)
        if (updated) {
            hikeDao.deleteOriginalRouteChunks(hike.id)
            if (restoredWalk != null) hikeWalkDao.insert(restoredWalk)
        }
        return if (updated) {
            RouteEditOutcome.Saved(originalRoute) to restoredStats
        } else {
            RouteEditOutcome.Refused(RouteEditRefusal.LINE_CHANGED) to null
        }
    }

    suspend fun markRouteChecksLooked(
        hikeId: HikeId,
        expectedCurrentRoute: List<RouteCoordinate>,
        expectedEdit: RouteEdit
    ): RouteEditOutcome = withContext(ioDispatcher) {
        if (shouldFailFirstSave()) return@withContext RouteEditOutcome.Refused(RouteEditRefusal.NOT_SAVED)
        runOutcomeCatching {
            database.withTransaction {
                val hike = hikeDao.getHikeById(hikeId.value)
                val currentRoute = if (hike != null) {
                    RouteEditEntityMapper.decodeRouteChunks(hikeDao.getRouteChunks(hikeId.value))
                } else {
                    emptyList()
                }
                val decoded = decodeRouteEditOrNull(hike?.routeEditJson)
                val matches = hike != null && expectedCurrentRoute.isSameLineAs(currentRoute) && decoded == expectedEdit
                when {
                    !matches -> RouteEditOutcome.Refused(RouteEditRefusal.LINE_CHANGED)
                    !decoded.isOwedALook -> RouteEditOutcome.Saved(currentRoute)
                    else -> {
                        val updated = hike.copy(routeEditJson = encodeRouteEdit(decoded.looked))
                        if (hikeDao.updateHike(updated) > 0) {
                            RouteEditOutcome.Saved(currentRoute)
                        } else {
                            RouteEditOutcome.Refused(RouteEditRefusal.LINE_CHANGED)
                        }
                    }
                }
            }
        }
    }

    /** Runs after the line is committed, so a cache that cannot be read or written never fails the save. */
    private suspend fun invalidateLocalElevationCache(
        hikeId: String,
        climbMeters: Double?,
        descentMeters: Double?,
        elevationRevision: String?
    ) {
        val existing = localStateRepairer.getLocalStateBestEffort(hikeId)
        val shouldPersist = existing != null || climbMeters != null || descentMeters != null
        if (shouldPersist) {
            localStateRepairer.upsertElevationMetricsBestEffort(
                hikeId = hikeId,
                climbMeters = climbMeters,
                descentMeters = descentMeters,
                elevationRouteRevision = elevationRevision
            )
        }
    }

    private fun encodeRouteChunks(hikeId: String, route: List<RouteCoordinate>): List<HikeRouteChunkEntity> =
        RouteBlobCodec.encodeChunked(route).mapIndexed { index, blob ->
            HikeRouteChunkEntity(hikeId = hikeId, chunkIndex = index, chunkBlob = blob)
        }

    private fun decodeRouteEditOrNull(raw: String?): RouteEdit? =
        raw?.let { runCatching { json.decodeFromString<RouteEdit>(it) }.getOrNull() }

    private suspend fun runOutcomeCatching(block: suspend () -> RouteEditOutcome): RouteEditOutcome = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: SQLException) {
        RouteEditOutcome.Refused(RouteEditRefusal.NOT_SAVED)
    } catch (_: IOException) {
        RouteEditOutcome.Refused(RouteEditRefusal.NOT_SAVED)
    } catch (_: IllegalStateException) {
        RouteEditOutcome.Refused(RouteEditRefusal.NOT_SAVED)
    }
}

private suspend fun TrailRouteCommits.writeRoute(
    database: OpenHikesDatabase,
    hikeId: HikeId,
    transaction: suspend () -> Pair<RouteEditOutcome, HikeRouteStatistics?>
) = write(hikeId, route = { (it.first as? RouteEditOutcome.Saved)?.route }) {
    database.withTransaction(transaction)
}

/** A hike's row, its edit record, and every stored line that record is measured on. */
private class SourceRows(
    val hike: HikeEntity,
    val edit: RouteEdit?,
    val current: List<HikeRouteChunkEntity>,
    val original: List<HikeOriginalRouteChunkEntity>,
    val raw: List<HikeRawRouteChunkEntity>
)

private object RouteEditEntityMapper {
    fun sourcesFrom(rows: SourceRows): RouteEditSources {
        val edit = rows.edit
        val current = decodeRouteChunks(rows.current)
        val unedited = RouteEditSources(current = current, distanceMeters = rows.hike.distanceMeters)
        return when {
            edit == null -> unedited.copy(isUnreadable = rows.hike.routeEditJson != null)
            !edit.describes(current) -> unedited.copy(edit = edit.rebased)
            else -> {
                val original = decodeOriginalChunks(rows.original)
                val hasOriginal = original.size > 1
                unedited.copy(
                    saved = if (hasOriginal) original else current,
                    raw = decodeRawChunks(rows.raw),
                    edit = edit,
                    isMissingOriginal = edit.original != null && !hasOriginal
                )
            }
        }
    }

    @Suppress("LongParameterList")
    fun updatedHike(
        hike: HikeEntity,
        baseEdit: RouteEdit,
        original: RouteEdit.Original,
        edited: EditedLine,
        newStats: HikeRouteStatistics,
        json: Json
    ): HikeEntity {
        val updatedEdit = baseEdit.copy(
            original = original,
            assembly = edited.assembly ?: baseEdit.assembly,
            trimStartMeters = edited.cuts.range?.start,
            trimEndMeters = edited.cuts.range?.endInclusive,
            trimEndPauses = if (edited.cuts.range == null || edited.cuts.takingOff.isEmpty) {
                null
            } else {
                edited.cuts.takingOff.rawValue
            },
            steps = edited.steps,
            notOnFoot = edited.notOnFoot,
            lineRevision = edited.revision
        )
        val newDistance = max(0.0, min(edited.lengthMeters, hike.distanceMeters - edited.removedMeters))
        val updatedDuration = newStats.durationSeconds
            ?: hike.durationSeconds?.let { prior -> max(0.0, prior - edited.removedSeconds).takeIf { it > 0.0 } }
        return hike.copy(
            distanceMeters = newDistance,
            durationSeconds = updatedDuration,
            dateEpochMillis = resolveStartDate(hike.dateEpochMillis, edited.start, original),
            routePointCount = edited.route.size,
            routeEditJson = if (updatedEdit.isEmpty) null else json.encodeToString(updatedEdit),
            surfaceMetersJson = null,
            difficultyMetersJson = null
        )
    }

    fun copyAsOriginalChunks(hikeId: String, chunks: List<HikeRouteChunkEntity>): List<HikeOriginalRouteChunkEntity> =
        chunks.map { chunk ->
            HikeOriginalRouteChunkEntity(hikeId = hikeId, chunkIndex = chunk.chunkIndex, chunkBlob = chunk.chunkBlob)
        }

    fun decodeRouteChunks(chunks: List<HikeRouteChunkEntity>): List<RouteCoordinate> =
        RouteBlobCodec.decodeChunksOrEmpty(chunks.sortedBy { it.chunkIndex }.map { it.chunkBlob })

    // Revert promotes these very rows, so a gap matters even when the remaining bytes decode.
    fun decodeOriginalChunks(chunks: List<HikeOriginalRouteChunkEntity>): List<RouteCoordinate> = try {
        RouteBlobCodec.decodeIndexedChunksStrict(chunks.map { it.chunkIndex to it.chunkBlob })
    } catch (_: IllegalArgumentException) {
        emptyList()
    }

    fun decodeRawChunks(chunks: List<HikeRawRouteChunkEntity>): List<RouteCoordinate> =
        RouteBlobCodec.decodeChunksOrEmpty(chunks.sortedBy { it.chunkIndex }.map { it.chunkBlob })

    fun updateRecordedWalk(
        walk: HikeWalkEntity,
        edited: EditedLine,
        original: RouteEdit.Original,
        json: Json
    ): HikeWalkEntity {
        val savedWalk = original.recordedWalk
        val startedAt = when (val startClock = edited.start) {
            EditedLine.ClockEnd.Unchanged -> walk.startedAtEpochMillis
            is EditedLine.ClockEnd.Cut -> startClock.epochMillis
            EditedLine.ClockEnd.Uncut -> savedWalk?.startedAtEpochMillis ?: walk.startedAtEpochMillis
        }
        val endedAt = when (val endClock = edited.end) {
            EditedLine.ClockEnd.Unchanged -> walk.endedAtEpochMillis
            is EditedLine.ClockEnd.Cut -> endClock.epochMillis
            EditedLine.ClockEnd.Uncut -> savedWalk?.endedAtEpochMillis ?: walk.endedAtEpochMillis
        }
        return walk.copy(
            startedAtEpochMillis = startedAt,
            endedAtEpochMillis = max(startedAt, endedAt),
            distanceMeters = edited.lengthMeters,
            durationSeconds = max(0.0, walk.durationSeconds - edited.removedSeconds),
            coveredIntervalsJson = json.encodeToString(listOf(0.0, edited.lengthMeters)),
            furthestDistanceMeters = edited.lengthMeters,
            routeDistanceMeters = edited.lengthMeters,
            routeRevision = edited.revision
        )
    }

    fun restoreRecordedWalk(walk: HikeWalkEntity, original: RouteEdit.RecordedWalk, json: Json): HikeWalkEntity =
        walk.copy(
            startedAtEpochMillis = original.startedAtEpochMillis,
            endedAtEpochMillis = original.endedAtEpochMillis,
            distanceMeters = original.distanceMeters ?: original.routeDistanceMeters,
            durationSeconds = original.durationSeconds,
            coveredIntervalsJson = json.encodeToString(original.coveredIntervals),
            furthestDistanceMeters = original.furthestDistanceMeters,
            routeDistanceMeters = original.routeDistanceMeters,
            routeRevision = original.routeRevision
        )

    private fun resolveStartDate(
        currentDateMillis: Long,
        startClock: EditedLine.ClockEnd,
        original: RouteEdit.Original
    ): Long = when (startClock) {
        EditedLine.ClockEnd.Unchanged -> currentDateMillis
        is EditedLine.ClockEnd.Cut -> startClock.epochMillis
        EditedLine.ClockEnd.Uncut -> original.dateEpochMillis
    }
}
