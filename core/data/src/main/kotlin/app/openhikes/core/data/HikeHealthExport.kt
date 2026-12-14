package app.openhikes.core.data

import android.database.SQLException
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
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
 * turn comes. Only a recording finished with the switch on is filed. A route edit, a revert, and
 * a deletion are filed only for a hike that already has a filing, so an imported GPX or a drawn
 * trail never reaches Health Connect.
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
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : HikeHealthExport {
    private val turn = Mutex()

    /** Files a recording about to be saved as owed, when the hiker has the switch on. */
    suspend fun fileFinishedRecording(hikeId: HikeId) {
        if (!isSwitchedOn()) return
        storage { exportDao.fileOwed(hikeId.value, clock.nowEpochMillis()) }
    }

    /** Files an edit or a deletion as owed, for a hike that already has a filing. */
    suspend fun fileChange(hikeId: HikeId) {
        storage {
            if (exportDao.getByHikeId(hikeId.value) != null) {
                exportDao.fileOwed(hikeId.value, clock.nowEpochMillis())
            }
        }
    }

    /** Settles what [hikeId] owes on the application's scope, after whatever is ahead of it. */
    fun settleLater(hikeId: HikeId): Job = applicationScope.launch { settle(hikeId) }

    override fun onAppForegrounded(): Job = applicationScope.launch {
        val owed = storage { exportDao.getOwed() } ?: return@launch
        for (filing in owed) settle(HikeId(filing.hikeId))
    }

    private suspend fun settle(hikeId: HikeId) = turn.withLock {
        withContext(ioDispatcher) {
            val filing = storage { exportDao.getByHikeId(hikeId.value) }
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

    private suspend fun remove(filing: HealthConnectExportEntity) {
        val types = writableTypes() ?: return
        val outcome = if (HealthConnectDataType.EXERCISE in types) {
            gateway.deleteHikeSession(HikeId(filing.hikeId), types)
        } else {
            HealthConnectOutcome.REFUSED
        }
        if (outcome != HealthConnectOutcome.FAILED) forget(filing)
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
