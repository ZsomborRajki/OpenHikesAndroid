package app.openhikes.core.data

import android.database.SQLException
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.database.dao.HealthConnectExportDao
import app.openhikes.core.database.entity.HealthConnectExportEntity
import app.openhikes.core.model.HealthConnectAvailability
import app.openhikes.core.model.HealthConnectDataType
import app.openhikes.core.model.HikeHealthSession
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailWalkEndReason
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Keeps Health Connect in step with the hikes this device recorded while *Save hikes to Health
 * Connect* was on.
 */
interface HikeHealthExport {
    /**
     * Writes, replaces, or removes every session still owed, at each return to the foreground.
     *
     * @return The job doing it, for a test to wait on.
     */
    fun onAppForegrounded(): Job
}

/**
 * What this device owes Health Connect, filed in the device-local database and settled one hike
 * at a time.
 *
 * ## Owed from the save that keeps the hike
 *
 * Stop files the hike as owed *before* its save commits: a process ended between the two would
 * otherwise leave a saved hike that owes nothing, and no later pass would ever write it. A filing
 * whose save never landed finds its hike still a draft (left owed) or gone (forgotten) when its
 * turn comes. Only a recording finished with the switch on is filed. A route edit, a revert,
 * heights filled in from map data, and a deletion are filed only for a hike that already has a
 * filing, so an imported GPX or a drawn trail never reaches Health Connect.
 *
 * ## Written from the hike as it is now
 *
 * A filing holds no figures. Its turn reads the hike the library holds then, so a retry, an edit,
 * and an edit made while an older write was still owed all write the newest line. Every filing is a
 * new version, the session's client record version, and a turn settles only the version it wrote,
 * so a filing made while Health Connect was answering stays owed for the next turn.
 *
 * ## What is owed and what is not
 *
 * A write or a removal that failed for a reason that can pass stays owed and is made again at the
 * next return to the foreground. A refusal is the hiker's answer and owes nothing more: they do not
 * let OpenHikes write exercise, or Health Connect will not take the session. With the switch off
 * nothing is written, and an owed write waits for it. A deletion is the exception: a hike the hiker
 * deleted takes its session with it whatever the switch says, because leaving it would keep a walk
 * in Health Connect that the library no longer has.
 *
 * ## Asked before it is written
 *
 * A hike is marked as asked before Health Connect hears anything, because a write can land without
 * answering. That mark is what tells a deletion, or a line that lost its clock, to take a session
 * out; a hike never asked has nothing in Health Connect to remove.
 *
 * ## Never from temporary storage
 *
 * On a launch whose library could not be opened ([LibraryStorage]), nothing is filed and Health
 * Connect hears nothing. The filings are device-local rows beside the hikes they are for, so a
 * session written from the stand-in would be one no later launch could find, replace, or remove.
 */
@Singleton
@Suppress("LongParameterList")
internal class HealthConnectHikeExport @Inject constructor(
    private val gateway: HealthConnectGateway,
    private val exportDao: HealthConnectExportDao,
    private val hikes: OfflineFirstHikeRepository,
    private val userSettingsRepository: UserSettingsRepository,
    private val clock: OpenHikesClock,
    @ApplicationScope private val applicationScope: CoroutineScope,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val libraryStorage: LibraryStorage = LibraryStorage.Durable
) : HikeHealthExport {
    private val turn = Mutex()

    /**
     * Hikes whose local change is filed but not yet committed, counted per hike. A turn leaves them
     * alone, or it could write the hike as it was and settle the version filed for the change.
     * Held in memory only: after a restart whatever was filed is owed, and its turn reads the hike
     * as the change left it, or as it was if the change never landed, which is right either way.
     */
    private val changing = HashMap<String, Int>()

    /** Hikes a turn found [changing] and left, owed a turn once their last change is done. */
    private val putOff = HashSet<String>()
    private val changingLock = Mutex()

    /** Files a recording about to be saved as owed, when the hiker has the switch on. */
    suspend fun fileFinishedRecording(hikeId: HikeId) {
        if (!isSwitchedOn() || !libraryStorage.isDurable()) return
        storage { exportDao.fileOwed(hikeId.value, clock.nowEpochMillis()) }
    }

    /**
     * Files an edit or a deletion of [hikeId] as owed, when the hike already has a filing, around
     * [change], the local mutation it is for: no turn settles the hike until [change] returns, and
     * one is queued afterwards when [committed] says the change landed.
     *
     * When [unchanged] says for certain that [change] left the hike as it was, a filing that was
     * settled before is settled again, so a change that turned out to be nothing writes nothing.
     * Its version stays spent: the next filing is newer still.
     *
     * A caller cancelled before [change] starts never runs it. A [change] that throws, cancelled
     * once its commit was made for one, may have landed, so a turn is queued for it as for one
     * that committed. So is a turn another change queued while this one was under way: it found
     * the hike changing and left it.
     */
    suspend fun <T> fileChange(
        hikeId: HikeId,
        change: suspend () -> T,
        committed: (T) -> Boolean,
        unchanged: (T) -> Boolean = { false }
    ): T {
        var registered = false
        var mayHaveChanged = false
        var settledVersion: Long? = null
        var returned = false
        var turnPutOff = false
        val result = try {
            settledVersion = changingLock.withLock {
                changing[hikeId.value] = (changing[hikeId.value] ?: 0) + 1
                registered = true
                storage {
                    val before = exportDao.getByHikeId(hikeId.value) ?: return@storage null
                    mayHaveChanged = true
                    val version = exportDao.fileOwed(hikeId.value, clock.nowEpochMillis())
                    version.takeUnless { before.isOwed }
                }
            }
            mayHaveChanged = true
            currentCoroutineContext().ensureActive()
            change().also { returned = true }
        } finally {
            if (registered) {
                turnPutOff = withContext(NonCancellable) { finishChanging(hikeId) }
                if (!returned && (turnPutOff || mayHaveChanged)) settleLater(hikeId)
            }
        }
        if (committed(result)) {
            settleLater(hikeId)
        } else {
            try {
                if (settledVersion != null && unchanged(result)) {
                    storage { exportDao.settle(hikeId.value, settledVersion) }
                }
            } finally {
                if (turnPutOff) settleLater(hikeId)
            }
        }
        return result
    }

    /**
     * Counts one change of [hikeId] as done, answering whether the hike is no longer changing and
     * a turn found it changing meanwhile, so that turn is owed now.
     */
    private suspend fun finishChanging(hikeId: HikeId): Boolean = changingLock.withLock {
        val left = (changing[hikeId.value] ?: 1) - 1
        if (left > 0) {
            changing[hikeId.value] = left
            false
        } else {
            changing.remove(hikeId.value)
            putOff.remove(hikeId.value)
        }
    }

    /** Settles what [hikeId] owes on the application's scope, after whatever is ahead of it. */
    fun settleLater(hikeId: HikeId): Job = applicationScope.launch { settle(hikeId) }

    override fun onAppForegrounded(): Job = applicationScope.launch {
        val owed = storage { exportDao.getOwed() } ?: return@launch
        for (filing in owed) settle(HikeId(filing.hikeId))
    }

    private suspend fun settle(hikeId: HikeId) = turn.withLock {
        if (!libraryStorage.isDurable()) return@withLock
        withContext(ioDispatcher) {
            // Read under the same lock a change files under, so a filing read here is never one
            // whose change is still to commit; the change's own turn settles it once it has.
            val filing = changingLock.withLock {
                if (hikeId.value in changing) {
                    putOff += hikeId.value
                    null
                } else {
                    storage { exportDao.getByHikeId(hikeId.value) }
                }
            }
            if (filing != null && filing.isOwed) settle(filing, lookUp(hikeId))
        }
    }

    private suspend fun settle(filing: HealthConnectExportEntity, lookup: Lookup) {
        when (lookup) {
            Lookup.Unknown, Lookup.Unfinished -> Unit
            Lookup.Gone -> if (filing.wasAsked) remove(filing) else forget(filing)
            is Lookup.Finished -> if (isSwitchedOn()) {
                val session = lookup.session
                when {
                    session != null -> write(filing, session)
                    filing.wasAsked -> remove(filing)
                    else -> forget(filing)
                }
            }
        }
    }

    private suspend fun write(filing: HealthConnectExportEntity, session: HikeHealthSession) {
        val types = writableTypes() ?: return
        when {
            HealthConnectDataType.EXERCISE !in types -> refuse(filing)
            storage { exportDao.markAsked(filing.hikeId) } == null -> Unit
            else -> when (gateway.writeHikeSession(session, filing.version, types)) {
                HealthConnectOutcome.DONE -> storage { exportDao.settle(filing.hikeId, filing.version) }
                HealthConnectOutcome.REFUSED -> refuse(filing.copy(wasAsked = true))
                HealthConnectOutcome.FAILED -> Unit
            }
        }
    }

    /**
     * Takes the hike's records out. The link is forgotten only once every kind of record OpenHikes
     * writes could be removed: deleting the session leaves its distance or climb behind when that
     * permission was withdrawn since, so the removal stays owed until the hiker grants it again.
     */
    private suspend fun remove(filing: HealthConnectExportEntity) {
        val types = writableTypes() ?: return
        val outcome = if (HealthConnectDataType.EXERCISE in types) {
            gateway.deleteHikeSession(HikeId(filing.hikeId), types)
        } else {
            HealthConnectOutcome.REFUSED
        }
        if (outcome == HealthConnectOutcome.DONE && types.containsAll(HealthConnectDataType.entries)) forget(filing)
    }

    /**
     * A hike Health Connect was asked for keeps its filing, settled, so a later edit or deletion
     * still reaches whatever it holds; one never asked has nothing there and is forgotten.
     */
    private suspend fun refuse(filing: HealthConnectExportEntity) {
        if (filing.wasAsked) {
            storage { exportDao.settle(filing.hikeId, filing.version) }
        } else {
            forget(filing)
        }
    }

    private suspend fun forget(filing: HealthConnectExportEntity) {
        storage { exportDao.forget(filing.hikeId, filing.version) }
    }

    /** What OpenHikes may write now, or `null` when Health Connect cannot be reached to say. */
    private suspend fun writableTypes(): Set<HealthConnectDataType>? {
        if (gateway.availability() != HealthConnectAvailability.AVAILABLE) return null
        return gateway.grantedWriteTypes().getOrNull()
    }

    private suspend fun lookUp(hikeId: HikeId): Lookup = try {
        val hike = hikes.observeHike(hikeId).first()
        when {
            hike == null -> Lookup.Gone
            hike.isRecording -> Lookup.Unfinished
            else -> {
                val recordedWalk = hikes.observeWalks(hikeId).first()
                    .firstOrNull { it.endReason == TrailWalkEndReason.RECORDED }
                val climbMeters = hikes.observeLocalState(hikeId).first()?.climbMeters
                Lookup.Finished(HikeHealthSession.of(hike, recordedWalk, climbMeters))
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: SQLException) {
        Lookup.Unknown
    } catch (_: IllegalStateException) {
        Lookup.Unknown
    }

    private suspend fun isSwitchedOn(): Boolean = try {
        userSettingsRepository.userSettings.first().savesHikesToHealthConnect
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: IOException) {
        false
    }

    /** Runs a local-database call, answering `null` when the store could not be used. */
    private suspend fun <T> storage(block: suspend () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: SQLException) {
        null
    } catch (_: IllegalStateException) {
        null
    }

    private sealed interface Lookup {
        /** The library could not be read, which is no evidence the hike is gone. */
        data object Unknown : Lookup

        data object Gone : Lookup

        /** Still a recording draft: the save that keeps it has not landed. */
        data object Unfinished : Lookup

        /** A saved hike, and the session it is, or `null` for a line with no clock. */
        data class Finished(val session: HikeHealthSession?) : Lookup
    }
}
