package app.openhikes.core.location

import app.openhikes.core.common.RecordingTitle
import app.openhikes.core.common.RecordingTitleWords
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.RecordedHike
import app.openhikes.core.model.ExportedGpx
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingDistanceAccumulator
import app.openhikes.core.model.RecordingPreparation
import app.openhikes.core.model.RecordingPreparationResult
import app.openhikes.core.model.TrackJournalSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * The stopped hike the journal keeps until it can be saved ([KeptRecording]): what its card shows,
 * the GPX file *Share GPX File* hands over, and the hiker's *Discard*. Sharing reads the journal and
 * changes nothing; only a discard the hiker confirmed deletes it. Runs under the engine's lock.
 */
internal class KeptRecordingSupport(
    private val runtime: RecordingSessionRuntime,
    private val journal: TrackJournal,
    private val hikeRepository: HikeRepository,
    private val libraryStorage: LibraryStorage,
    private val titleWords: RecordingTitleWords,
    private val defaultDispatcher: CoroutineDispatcher,
    private val prepareSave: suspend (
        session: TrackJournalSession,
        customName: String?,
        offeredTitle: String?
    ) -> PendingPreparedSave?
) {
    /**
     * Ends a recording this launch cannot save: its journal, already finished with the end, the
     * pauses and the name the Stop showed or the hiker typed, stays on disk for the first launch
     * that can open the library. The name worked out now (the start's town, a trail matched) goes
     * into it too, so that launch saves the hike under the name this Stop would have; if that write
     * fails, it works the name out again, as it does for a Stop the process died during.
     */
    suspend fun keepUntilLibraryOpens(pending: PendingPreparedSave): Result<Hike> {
        val sessionId = pending.session.metadata.sessionId
        try {
            journal.retitle(pending.title)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: TrackJournalException) {
            // The journal still holds the Stop's end, pauses and name.
        }
        runtime.keptRecording = KeptRecording(
            sessionId = sessionId,
            summary = summary(pending.session, pending.title),
            waitsFor = KeptRecordingWait.LIBRARY
        )
        runtime.resetSession()
        return Result.failure(RecordingKeptException(sessionId))
    }

    /**
     * What the kept hike's card shows of [session]: the name it will be saved under ([title] unless
     * the hiker typed one), when it began, and its distance and time as its points give them, read
     * the same way at the Stop that kept it and at every launch after.
     */
    suspend fun summary(session: TrackJournalSession, title: String?): KeptRecordingSummary {
        val metadata = session.metadata
        val normalized = RecordingPreparation.normalizedPoints(session.points)
        val prepared = withContext(defaultDispatcher) {
            RecordingPreparation.prepareForSave(
                points = normalized,
                startedAtEpochMillis = metadata.startedAtEpochMillis
            )
        }
        val success = (prepared as? RecordingPreparationResult.Success)?.prepared
        val distanceMeters = success?.distanceMeters
            ?: RecordingDistanceAccumulator().apply { normalized.forEach(::append) }.distanceMeters
        return KeptRecordingSummary(
            name = RecordedHike.boundedCustomName(metadata.customName)
                ?: RecordedHike.boundedTitle(
                    title ?: RecordingTitle.defaultTitle(metadata.startedAtEpochMillis, titleWords)
                ),
            startedAtEpochMillis = metadata.startedAtEpochMillis,
            distanceMeters = distanceMeters,
            recordedSeconds = success?.recordedSeconds,
            placesAvailable = session.sharePlaces != null
        )
    }

    /**
     * Prepares and names the kept recording the same way as a save ([RecordingRecoverySupport]),
     * then exports the route and any available places from the journal.
     */
    suspend fun export(kept: KeptRecording): Result<ExportedGpx> {
        val pending = try {
            journal.loadSession()
                ?.takeIf { it.metadata.sessionId == kept.sessionId && !it.metadata.isSettled }
                ?.let { found ->
                    val metadata = found.metadata
                    prepareSave(
                        found,
                        metadata.customName,
                        metadata.title?.takeUnless { title ->
                            title == RecordingTitle.defaultTitle(metadata.startedAtEpochMillis, titleWords)
                        }
                    )
                }
        } catch (error: TrackJournalException) {
            return Result.failure(error)
        }
        return if (pending == null) {
            Result.failure(IllegalStateException("The kept recording cannot be read as a hike"))
        } else {
            val summary = kept.summary
            val placesAvailable = pending.session.sharePlaces != null
            if (summary != null && summary.placesAvailable != placesAvailable) {
                val updated = kept.copy(summary = summary.copy(placesAvailable = placesAvailable))
                runtime.keptRecording = updated
                runtime.stateFlow.value = runtime.stateFlow.value.copy(keptRecording = updated)
            }
            Result.success(
                withContext(defaultDispatcher) {
                    RecordedHike.gpx(
                        hikeId = HikeId(pending.session.metadata.sessionId),
                        title = pending.title,
                        customName = pending.customName,
                        startedAtEpochMillis = pending.session.metadata.startedAtEpochMillis,
                        prepared = pending.prepared,
                        places = pending.session.sharePlaces.orEmpty()
                    )
                }
            )
        }
    }

    /**
     * Deletes the kept hike's journal, as the hiker asked, and lets recording start again. A draft it
     * may have in a library this launch can open goes too; one in a library it cannot open is left to
     * the orphaned-draft sweep of the next launch that can. A saved hike is never touched.
     * Incomplete journal cleanup is reported so it can be retried.
     */
    suspend fun discard(kept: KeptRecording): Boolean {
        try {
            journal.discard()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: TrackJournalException) {
            return false
        }
        val sessionId = kept.sessionId
        if (libraryStorage.isDurable()) {
            if (sessionId != null) {
                runCatching { hikeRepository.deleteRecordingDraft(HikeId(sessionId)) }
            } else {
                runCatching { hikeRepository.deleteOwnedOrphanedRecordingDrafts(exceptHikeId = null) }
            }
        }
        runtime.keptRecording = null
        runtime.resetSession()
        return true
    }
}
