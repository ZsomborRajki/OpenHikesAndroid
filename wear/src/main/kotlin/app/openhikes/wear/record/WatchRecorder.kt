package app.openhikes.wear.record

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.HikeClockUse
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.watch.WatchJournalRead
import app.openhikes.core.common.watch.WatchWalkOutbox
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.common.watch.coveringWalkId
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.WatchAutoPause
import app.openhikes.core.model.WatchJournalEntry
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.core.model.WatchQueueHold
import app.openhikes.core.model.WatchRecordingSession
import app.openhikes.core.model.WatchWalk
import app.openhikes.wear.follow.TrailFollowController
import app.openhikes.wear.follow.WatchLocationSource
import app.openhikes.wear.link.PhoneRecordingRepository
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Starts and keeps the system's foreground service while the watch records, so fixes keep coming
 * with the screen off.
 */
interface RecordingServiceStarter {
    /**
     * Called only on a tap in the app on screen (Start, Continue, Resume): Android starts a
     * `location` service only from there. `false` when Android refused at once; a service that
     * starts says whether it could enter the foreground through [WatchRecorder.onServiceRunning] or
     * [WatchRecorder.onServiceRefused].
     */
    fun start(): Boolean
}

/**
 * Records a hike on the watch alone: the watch owns it, from Start to Stop, with or without its
 * phone, and hands the stopped walk to the phone later ([WatchWalkSender]).
 *
 * ## One recording, one owner
 *
 * A phone recording outranks the watch's: Start (and Continue) does nothing while the phone is
 * recording, or while the watch is still asking whether it is ([WatchStartRefusal]). The phone is
 * not told of the watch's recording and may start its own meanwhile: that is a second recording
 * with its own owner, and neither touches the other.
 *
 * ## Nothing lost
 *
 * Every step is written to the journal ([WatchJournalStore]) before the walk takes it in, so the
 * walk on screen is never ahead of the one on disk, and a process that dies loses at most the
 * entry being written. A journal found at the next start is a walk interrupted: the hiker carries it
 * on (the gap is a pause, so it is never distance), saves it as it stood, or discards it, and Start
 * waits until they choose. A journal that cannot be read is not taken for none.
 *
 * A pause alone does not wait for the disk, whoever asks for it (the hiker, a lost service, a
 * location feed that ended, or the walk itself): the clock stops at the tap, even while a fix is
 * still being written ([stopShownClock]), and no later fix counts ([pauseNow]). One the full
 * storage would not take is written as soon as there is space, and no fix is taken before it is, so
 * the journal never joins the line across it. A process that dies first leaves a journal that ends
 * at its last fix, and the walk is carried on or saved from there. Resume and Stop do wait: neither
 * can say that the walk goes on, or is kept, before the disk has answered.
 *
 * Stop writes the walk to [WatchWalkOutbox] whole, then lets the journal go; a walk that cannot be
 * written keeps its journal and says so ([WatchRecordingState.Unsaved]). A walk with no leg to
 * draw is too short to keep, by the phone's own rule ([WatchWalk.isWorthKeeping]).
 *
 * The sender never offers a walk this recorder may still replace ([WatchQueueHold]): every walk
 * until the journal is read (or while it cannot be), then the walk being recorded, saved, or waited
 * on, until it is kept or thrown away. Each action sets the hold as it ends ([act]).
 *
 * ## Never recording without its service
 *
 * Fixes keep coming with the screen off only inside the `location` foreground service, and Android
 * starts one only while the app is in front. So Start and Continue start it on the tap, before
 * they wait to hear whether the phone records (it stops itself again if the phone is), and Resume
 * starts it again. A start Android refuses ends the tap with nothing begun
 * ([WatchStartRefusal.SERVICE]); a service lost under a walk that is recording pauses the walk and
 * says why ([WatchRecordingState.Active.serviceRefused]), so no surface ever shows a walk recording
 * that gets no fixes. Resume, from the app on screen, tries again.
 *
 * ## Pausing by itself
 *
 * A hiker who stands still for five minutes has stopped, and the walk pauses by the phone's rule
 * ([WatchAutoPause]), from the moment they stopped; it goes on from their first steps away. Only
 * this pause ends by itself, so only it goes on asking for fixes, as often as while recording: the
 * rule is sure of a departure some way out, and the ground up to there must not be lost. A pause is
 * otherwise the hiker's to end, and an automatic one becomes theirs ([WatchJournalEntry.Paused])
 * when they press Pause during it, when Location or the service goes, and when the phone's
 * Auto-Pause switch is turned off ([WatchAutoPauseSwitch]). Resume ends it at once, and so does
 * Continue after the process died during one: both are the hiker saying they walk on.
 *
 * ## Taps on the wrist
 *
 * A walk that starts, pauses, resumes, or stops is confirmed by one tap on the wrist
 * ([RecordingWristTapper]), once it has happened and is shown, never for the press alone:
 *
 * - Start, Continue and Resume, once the journal took them and Android let their service into the
 *   foreground ([onServiceRunning]). Its answer mostly comes while the journal is being written; the
 *   tap alone waits for it, not the walk. Refused, they tap nothing.
 * - A pause as it begins, for it does not wait for the disk either, nor is it undone by it.
 * - Stop, once the walk is kept, or known to be too short to keep.
 *
 * What the walk does by itself taps the same as a button: with the wrist down, nothing else says that
 * it stopped counting, or goes on. Finding an interrupted walk at the app's start changes nothing and
 * taps nothing; its Continue is a start and its Save an end.
 *
 * ## Location
 *
 * Fixes come from the same source and cadence as following a trail ([WatchLocationSource]), are
 * asked for only while recording or paused by itself, not in any other pause or once stopped, and
 * are kept by the phone's own recording rules ([WatchRecordingSession]). When the location feed
 * ends on its own (Location switched off, no provider, or permission gone), the walk is paused and
 * says why ([WatchRecordingState.Active.locationUnavailable]) rather than leaving a running clock
 * with no fixes coming. It stays paused when Location is back, however soon: only the hiker
 * resumes. Start, Continue and Resume with Location off begin nothing and say so
 * ([WatchStartRefusal.LOCATION_OFF]). A walk begun while following a trail is named after it.
 *
 * ## Time
 *
 * Everything a walk is timed by, its fixes, pauses and end, is on the hike clock ([HikeClock]), held
 * from Start to Stop, so a watch whose own clock is wrong, or is put right by the phone mid-walk,
 * loses no fix and keeps the walk's times in order. The journal marks that clock as the walk begins,
 * at each resume, and at the first point after the watch's own clock was changed, and a walk carried
 * on by a later process carries it on too.
 */
@Singleton
@Suppress("LongParameterList", "TooManyFunctions") // Each seam a test replaces; one call per action.
class WatchRecorder @Inject constructor(
    private val journal: WatchJournalStore,
    private val outbox: WatchWalkOutbox,
    private val location: WatchLocationSource,
    private val service: RecordingServiceStarter,
    private val tapper: RecordingWristTapper,
    private val phone: PhoneRecordingRepository,
    private val follow: TrailFollowController,
    private val sender: WatchWalkSender,
    private val units: WatchDistanceUnitSource,
    private val autoPauseSwitch: WatchAutoPauseSwitch,
    private val clock: HikeClock,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @ApplicationScope private val scope: CoroutineScope
) {
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow<WatchRecordingState>(WatchRecordingState.Loading)

    /** The walk recording or paused; read and replaced only under [mutex]. */
    private var session: WatchRecordingSession? = null

    /** A walk read back from its journal, waiting for the hiker's choice; under [mutex]. */
    private var interrupted: WatchRecordingSession? = null

    /** The stopped walk that could not be written, and its distance; under [mutex]. */
    private var unsaved: Pair<WatchWalk, Double>? = null

    /**
     * A kept walk whose journal would not go; under [mutex]. Sent, it would leave the phone with it
     * and the journal reading as a walk interrupted, which carried on would reach the phone again
     * longer: so it waits until its journal goes (a later Stop, Start, or launch removes or
     * replaces the file).
     */
    private var lingeringJournal: String? = null
    private var fixes: Job? = null

    /** Identifies the active fix collector so a cancelled or late one never touches a later state; under [mutex]. */
    private var fixesGeneration = 0L

    /** What became of the service since the last tap that started it. */
    @Volatile
    private var serviceAnswer = ServiceAnswer.AWAITED

    /** The tap of a walk that records, but whose service has not answered yet; under [mutex]. */
    private var tapDue: RecordingTap? = null

    /** The walk was paused because its service was lost; under [mutex]. */
    private var pausedForService = false

    /** The walk was paused because its location feed ended; under [mutex]. */
    private var pausedForLocation = false

    /** When the hiker stopped, and when they walk on; under [mutex]. */
    private val autoPause = WatchAutoPause()

    /** Asks [autoPause] once more when a stop would be long enough, should GPS go quiet; under [mutex]. */
    private var stopCheck: Job? = null

    /**
     * The pauses the journal could not take, in their order; under [mutex]. The walk is paused all
     * the same ([record]) and the journal keeps what it had, until [retryUnwrittenPauses] writes
     * them, or whatever ends the pause does before its own entry. Two only when an automatic pause
     * became the hiker's meanwhile.
     */
    private val unwrittenPauses = ArrayDeque<WatchJournalEntry>()

    /** Tries [unwrittenPauses] again now and then, while there are any; under [mutex]. */
    private var pauseRetry: Job? = null

    /** The last entry could not be written to the journal, so a fix was not counted; under [mutex]. */
    private var storageFull = false

    val state: StateFlow<WatchRecordingState> = mutableState.asStateFlow()

    /** Reads the journal once a run, at the app's start. */
    fun load(): Job = act { if (mutableState.value == WatchRecordingState.Loading) readJournal() }

    fun start(): Job = act {
        if (mutableState.value !is WatchRecordingState.Idle) return@act
        mutableState.value = WatchRecordingState.Idle(isStarting = true)
        val refusal = startRefusal()
        if (refusal != null) {
            mutableState.value = WatchRecordingState.Idle(refusal)
            return@act
        }
        clock.hold(HikeClockUse.RECORDING)
        val mark = clock.mark()
        val began = WatchJournalEntry.Began(
            walkId = UUID.randomUUID().toString(),
            startedAtEpochMillis = mark.epochMillis,
            trailName = follow.state.value?.title,
            clockMark = mark
        )
        if (!write { journal.begin(began) }) {
            mutableState.value = WatchRecordingState.Idle(WatchStartRefusal.STORAGE)
            return@act
        }
        // The new journal took the place of any that would not go.
        lingeringJournal = null
        val walk = WatchRecordingSession.begin(began)
        session = walk
        pausedForService = false
        pausedForLocation = false
        unwrittenPauses.clear()
        storageFull = false
        carryOn(walk, RecordingTap.STARTED)
    }

    fun pause(): Job {
        val tappedAt = clock.nowEpochMillis()
        stopShownClock(tappedAt)
        return act {
            val walk = session ?: return@act
            // A second Pause changes nothing, nor why the walk is paused. The walk's own is taken over.
            if (!walk.isPaused || walk.isAutoPaused) pauseNow(walk, tappedAt)
        }
    }

    fun resume(): Job = act {
        val walk = session ?: return@act
        val mark = clock.mark()
        val entry = walk.resumeEntry(mark.epochMillis, mark) ?: return@act
        if (locationRefusal() != null) {
            pauseNow(walk, mark.epochMillis, forLocation = true)
            return@act
        }
        // The service may have been lost while paused: started again on the tap, from the screen.
        if (startService() != null) {
            pauseNow(walk, mark.epochMillis, forService = true)
            return@act
        }
        // Location and the service are there again: neither is why the walk is paused any more.
        pausedForService = false
        pausedForLocation = false
        if (!writeUnwrittenPauses()) {
            publish()
            return@act
        }
        // Location may have gone off while the disk took that pause.
        if (locationRefusal() != null) {
            pauseNow(walk, mark.epochMillis, forLocation = true)
            return@act
        }
        if (!append(entry)) {
            publish()
            return@act
        }
        walk.apply(entry)
        carryOn(walk, RecordingTap.RESUMED)
    }

    /** The recording service is in the foreground: a walk that waited only for that is confirmed. */
    fun onServiceRunning(): Job {
        serviceAnswer = ServiceAnswer.RUNNING
        return act {
            tapDue?.let(tapper::tap)
            tapDue = null
        }
    }

    /**
     * The recording service could not enter the foreground (Android refused it, or took location
     * back). A Start or Continue still waiting ends refused; a walk recording is paused, and says
     * why, rather than shown recording without fixes. The wrist is told only of a walk it was told
     * was recording.
     */
    fun onServiceRefused(): Job {
        serviceAnswer = ServiceAnswer.REFUSED
        val lostAt = clock.nowEpochMillis()
        stopShownClock(lostAt)
        return act { session?.let { pauseNow(it, lostAt, forService = true, isFelt = tapDue == null) } }
    }

    /** Stops and keeps the walk. The screen asks the hiker first. */
    fun stop(): Job = act {
        val walk = session ?: return@act
        stopFixes()
        tapDue = null
        // The journal should end as the walk does: if it outlives this Stop, that is how the next
        // launch knows its walk for the one kept.
        writeUnwrittenPauses()
        session = null
        unwrittenPauses.clear()
        keep(walk.finish(clock.nowEpochMillis()), walk.distanceMeters)
        val outcome = (state.value as? WatchRecordingState.Stopped)?.outcome
        // A successful save already asks to send. A short or unsaved Stop can still release
        // earlier waiting hikes, through the ordinary check on the phone's recording.
        if (outcome !is WatchStopOutcome.Kept) sender.recordingEnded()
    }

    /** Carries an interrupted walk on from now; the time it was not recording is a pause. */
    fun continueInterrupted(): Job = act {
        val walk = interrupted ?: return@act
        val current = (mutableState.value as? WatchRecordingState.Interrupted)?.copy(refusal = null, isStarting = false)
            ?: return@act
        mutableState.value = current.copy(isStarting = true)
        val refusal = startRefusal()
        if (refusal != null) {
            mutableState.value = current.copy(refusal = refusal)
            return@act
        }
        clock.hold(
            HikeClockUse.RECORDING,
            from = walk.clockMark,
            notBeforeEpochMillis = walk.lastRecordedAtEpochMillis
        )
        val mark = clock.mark()
        val entries = walk.continueEntries(mark.epochMillis, mark)
        if (!write { entries.forEach(journal::append) }) {
            mutableState.value = current.copy(refusal = WatchStartRefusal.STORAGE)
            return@act
        }
        entries.forEach(walk::apply)
        interrupted = null
        session = walk
        pausedForService = false
        pausedForLocation = false
        unwrittenPauses.clear()
        carryOn(walk, RecordingTap.STARTED)
    }

    /** Saves an interrupted walk as it stood when it was last recording. */
    fun saveInterrupted(): Job = act {
        val walk = interrupted ?: return@act
        interrupted = null
        keep(walk.finish(walk.lastRecordedAtEpochMillis), walk.distanceMeters)
    }

    /** Writes a walk that could not be written at Stop again. */
    fun retrySave(): Job = act { unsaved?.let { (walk, distance) -> keep(walk, distance) } }

    /** Reads an unreadable journal again. */
    fun retryRead(): Job = act { if (mutableState.value is WatchRecordingState.Unreadable) readJournal() }

    /**
     * Deletes the journal of an interrupted, unreadable, or unsaved walk; the screen asks first.
     * A journal that cannot be deleted stays, and the screen says so.
     */
    fun discard(): Job = act {
        val current = mutableState.value
        val discardable = current is WatchRecordingState.Interrupted ||
            current is WatchRecordingState.Unreadable ||
            current is WatchRecordingState.Unsaved
        if (!discardable) return@act
        if (write { journal.remove() }) {
            interrupted = null
            unsaved = null
            lingeringJournal = null
            mutableState.value = WatchRecordingState.Idle()
        } else {
            mutableState.value = when (current) {
                is WatchRecordingState.Interrupted -> current.copy(discardFailed = true)
                is WatchRecordingState.Unsaved -> current.copy(discardFailed = true)
                is WatchRecordingState.Unreadable -> current.copy(discardFailed = true)
            }
        }
    }

    /** The hiker read how the Stop ended, or the note under the buttons that says why one did nothing. */
    fun acknowledge(): Job = act {
        mutableState.value = when (val current = mutableState.value) {
            is WatchRecordingState.Stopped -> WatchRecordingState.Idle()
            is WatchRecordingState.Idle -> current.copy(refusal = null)
            is WatchRecordingState.Interrupted -> current.copy(refusal = null, discardFailed = false)
            is WatchRecordingState.Unreadable -> current.copy(discardFailed = false)
            is WatchRecordingState.Unsaved -> current.copy(discardFailed = false)
            WatchRecordingState.Loading, is WatchRecordingState.Active -> current
        }
    }

    private fun act(block: suspend () -> Unit): Job = scope.launch {
        mutex.withLock {
            try {
                block()
            } finally {
                sender.hold(queueHold())
                if (session == null) clock.release(HikeClockUse.RECORDING)
            }
        }
    }

    /** What the sender must hold back now; under [mutex]. */
    private fun queueHold(): WatchQueueHold {
        val walkId = session?.walkId ?: interrupted?.walkId ?: unsaved?.first?.id ?: lingeringJournal
        return when {
            walkId != null -> WatchQueueHold.Walk(walkId)
            mutableState.value == WatchRecordingState.Loading -> WatchQueueHold.Everything
            mutableState.value is WatchRecordingState.Unreadable -> WatchQueueHold.Everything
            else -> WatchQueueHold.None
        }
    }

    /**
     * Why a Start or Continue cannot begin, before anything of it is written. Location is asked for
     * again at the end: the phone can take seconds to answer, and Location may go off meanwhile.
     */
    private suspend fun startRefusal(): WatchStartRefusal? =
        locationRefusal() ?: startService() ?: phoneRefusal() ?: serviceRefusal() ?: locationRefusal()

    /** Starts the recording service on a tap: [WatchStartRefusal.SERVICE] when Android refused. */
    private fun startService(): WatchStartRefusal? {
        serviceAnswer = ServiceAnswer.AWAITED
        return if (service.start()) null else WatchStartRefusal.SERVICE
    }

    /** [WatchStartRefusal.SERVICE] when the service started on the tap could not stay. */
    private fun serviceRefusal(): WatchStartRefusal? =
        WatchStartRefusal.SERVICE.takeIf { serviceAnswer == ServiceAnswer.REFUSED }

    private fun locationRefusal(): WatchStartRefusal? = when {
        !location.hasPreciseLocation() -> WatchStartRefusal.NEEDS_LOCATION
        !location.isLocationOn() -> WatchStartRefusal.LOCATION_OFF
        else -> null
    }

    /**
     * Why the phone keeps the watch from recording now. Waits for the phone's answer while the
     * watch is still asking whether it records, as long as the phone has to answer before its
     * silence counts as nothing recording.
     */
    private suspend fun phoneRefusal(): WatchStartRefusal? {
        if (phone.state.value.display == WatchPhoneRecordingDisplay.Checking) {
            phone.requestReadingIfQuiet()
            withTimeoutOrNull(PHONE_CHECK_TIMEOUT_MILLIS) {
                phone.state.first { it.display != WatchPhoneRecordingDisplay.Checking }
            }
        }
        return when (phone.state.value.display) {
            is WatchPhoneRecordingDisplay.Active -> WatchStartRefusal.PHONE_RECORDING
            WatchPhoneRecordingDisplay.Checking -> WatchStartRefusal.CHECKING_PHONE
            else -> null
        }
    }

    private suspend fun readJournal() {
        val read = try {
            withContext(ioDispatcher) { journal.read() }
        } catch (_: IOException) {
            mutableState.value = WatchRecordingState.Unreadable(mayBeSettled = true)
            return
        }
        val recovered = (read as? WatchJournalRead.Entries)?.let { WatchRecordingSession.replay(it.entries) }
        mutableState.value = when {
            read == null -> WatchRecordingState.Idle()
            read is WatchJournalRead.Entries && read.entries.isEmpty() -> {
                // An empty file holds no walk: nothing was ever written to it.
                write { journal.remove() }
                WatchRecordingState.Idle()
            }
            recovered == null -> WatchRecordingState.Unreadable()
            else -> resolveRecovered(recovered, lostRecords = read.skippedRecords > 0)
        }
    }

    /**
     * Whether the journal's walk, [recovered], is already kept: then the process died between Stop
     * keeping it and its journal going, and the journal goes now. [lostRecords] when the journal
     * read back without some of its records, whose replay can only miss fixes the kept walk has.
     */
    private suspend fun resolveRecovered(recovered: WatchRecordingSession, lostRecords: Boolean): WatchRecordingState {
        val journalWalk = recovered.finish(recovered.lastRecordedAtEpochMillis)
        val coveredBy = try {
            withContext(ioDispatcher) { outbox.coveringWalkId(journalWalk, allowingReplayGaps = lostRecords) }
        } catch (_: IOException) {
            // A temporary listing/read error is not proof there is no queued version: keep the
            // journal and hold the queue until the outbox can be checked again.
            return WatchRecordingState.Unreadable(mayBeSettled = true)
        }
        return if (coveredBy != null) {
            // Stopped and kept, then the process died before the journal went: it is done. Until it
            // goes, its walk and every version derived from it wait ([WatchQueueHold.Walk]).
            lingeringJournal = recovered.walkId.takeUnless { write { journal.remove() } }
            WatchRecordingState.Idle()
        } else {
            interrupted = recovered
            WatchRecordingState.Interrupted(
                distanceMeters = recovered.distanceMeters,
                distanceUnit = units.current(),
                stoppedAtEpochMillis = recovered.lastRecordedAtEpochMillis
            )
        }
    }

    /** Writes a stopped walk to the outbox, then lets its journal go. */
    private suspend fun keep(walk: WatchWalk, distance: Double) {
        if (!walk.isWorthKeeping) {
            write { journal.remove() }
            unsaved = null
            mutableState.value = WatchRecordingState.Stopped(WatchStopOutcome.TooShort)
            tapper.tap(RecordingTap.STOPPED)
            return
        }
        val keptId = writeValue { outbox.put(walk) }
        if (keptId != null) {
            // A journal that will not go is found beside its kept walk at the next start, and let go;
            // until it goes, the walk is not sent, nor the version a Save kept under a derived id.
            lingeringJournal = walk.id.takeUnless { write { journal.remove() } }
            unsaved = null
            mutableState.value = WatchRecordingState.Stopped(WatchStopOutcome.Kept(keptId, distance, units.current()))
            tapper.tap(RecordingTap.STOPPED)
            sender.reload()
            sender.send()
        } else {
            unsaved = walk to distance
            mutableState.value = WatchRecordingState.Unsaved(distance, units.current())
        }
    }

    /**
     * Shows [walk] as its journal now has it, and while it records asks for its fixes and gives [tap],
     * at once or as soon as its service runs. When its service was refused while the disk was writing,
     * it is paused again where it began or resumed, without being shown recording, and without a tap.
     */
    private suspend fun carryOn(walk: WatchRecordingSession, tap: RecordingTap) {
        if (serviceAnswer == ServiceAnswer.REFUSED) {
            pauseNow(walk, walk.lastRecordedAtEpochMillis, forService = true, isFelt = false)
        } else {
            publish()
            if (!walk.isPaused) {
                if (serviceAnswer == ServiceAnswer.RUNNING) tapper.tap(tap) else tapDue = tap
                startFixes()
            }
        }
    }

    /**
     * Stops the clock on screen at [atEpochMillis], ahead of the pause itself, which waits its turn
     * behind whatever is being written.
     */
    private fun stopShownClock(atEpochMillis: Long) = mutableState.update { current ->
        if (current is WatchRecordingState.Active && !current.isPaused) {
            val active = current.clock.activeMillisAt(atEpochMillis)
            current.copy(clock = WatchWalkClock(active, atEpochMillis, isRunning = false))
        } else {
            current
        }
    }

    /**
     * The one way a walk is paused until the hiker resumes it, whoever asks: the hiker, the service
     * it lost ([forService]), or the location feed that ended ([forLocation]). A walk paused by
     * itself is taken over; one paused already any other way only learns why it cannot resume. Not
     * [isFelt] when the wrist was never told that the walk records.
     */
    private suspend fun pauseNow(
        walk: WatchRecordingSession,
        atEpochMillis: Long,
        forService: Boolean = false,
        forLocation: Boolean = false,
        isFelt: Boolean = true
    ) {
        // One that takes over an automatic pause stood still already.
        val wasRecording = !walk.isPaused
        stopFixes()
        tapDue = null
        pausedForService = forService
        pausedForLocation = forLocation
        val entry = walk.pauseEntry(atEpochMillis)
        if (entry != null) record(walk, entry, isFelt = isFelt && wasRecording) else publish()
    }

    /**
     * Pauses a walk whose hiker stopped at [stoppedAtEpochMillis], and goes on listening for them to
     * walk on.
     */
    private suspend fun pauseByItself(walk: WatchRecordingSession, stoppedAtEpochMillis: Long) {
        stopCheck?.cancel()
        stopCheck = null
        walk.autoPauseEntry(stoppedAtEpochMillis)?.let { record(walk, it, isFelt = true) }
    }

    /**
     * Pauses [walk] with [entry]. The clock stops, and the wrist is told when it [isFelt], before the
     * disk is asked, however long it takes, and also when it will not take the pause, which is then
     * written as soon as it does.
     */
    private suspend fun record(walk: WatchRecordingSession, entry: WatchJournalEntry, isFelt: Boolean) {
        walk.apply(entry)
        unwrittenPauses += entry
        publish()
        if (isFelt) tapper.tap(RecordingTap.PAUSED)
        if (!writeUnwrittenPauses()) retryUnwrittenPauses()
        publish()
    }

    /**
     * Tries the pauses again until the disk takes them, so the break is on disk without a Resume.
     * Ends once they are written, here or by whatever ends the pause, and when the walk stops.
     */
    private fun retryUnwrittenPauses() {
        if (pauseRetry != null) return
        pauseRetry = scope.launch {
            var isWaiting = true
            while (isWaiting) {
                delay(PAUSE_RETRY_MILLIS)
                mutex.withLock {
                    if (unwrittenPauses.isNotEmpty() && writeUnwrittenPauses()) publish()
                    isWaiting = unwrittenPauses.isNotEmpty()
                    if (!isWaiting) pauseRetry = null
                }
            }
        }
    }

    /** Writes the pauses the disk would not take, if any, in order; `false` while it still will not. */
    private suspend fun writeUnwrittenPauses(): Boolean {
        while (unwrittenPauses.isNotEmpty()) {
            if (!append(unwrittenPauses.first())) return false
            unwrittenPauses.removeFirst()
        }
        return true
    }

    /** Writes [entry] to the journal and notes whether there was space; `false` when there was not. */
    private suspend fun append(entry: WatchJournalEntry): Boolean {
        val written = write { journal.append(entry) }
        storageFull = !written
        return written
    }

    private fun startFixes() {
        stopFixes()
        val walk = session ?: return
        val generation = fixesGeneration
        fixes = scope.launch {
            location.fixes().collect { fix -> onFix(walk, generation, fix) }
            onLocationEnded(walk, generation)
        }
    }

    private fun stopFixes() {
        fixesGeneration += 1
        fixes?.cancel()
        fixes = null
        stopCheck?.cancel()
        stopCheck = null
        autoPause.reset()
    }

    private suspend fun onFix(walk: WatchRecordingSession, generation: Long, fix: LocationFix) {
        mutex.withLock {
            if (session !== walk || fixesGeneration != generation) return
            take(walk, clock.placed(fix), clock.nowEpochMillis())
        }
    }

    /** What a fix received at [receivedAt] does to the walk; under [mutex]. */
    private suspend fun take(walk: WatchRecordingSession, fix: LocationFix, receivedAt: Long) {
        if (walk.isAutoPaused) {
            waitForDeparture(walk, fix, receivedAt)
            return
        }
        // Every fix counts for whether the hiker stopped, also one the walk does not keep.
        val stoppedAt = when {
            !walk.isRecording(fix) -> null
            autoPauseSwitch.isOn() -> autoPause.observe(fix, receivedAt)
            else -> {
                autoPause.reset()
                null
            }
        }
        if (stoppedAt != null) {
            pauseByItself(walk, stoppedAt)
        } else {
            scheduleStopCheck(walk)
            keepFix(walk, fix, receivedAt)
        }
    }

    private suspend fun keepFix(walk: WatchRecordingSession, fix: LocationFix, receivedAt: Long) {
        val point = walk.admit(fix, receivedAt) ?: return
        val entry = WatchJournalEntry.Point(point, clockMark = walk.newsOfClock(clock.mark()))
        // A fix that cannot be written is not kept: the walk on screen never runs ahead of the
        // one on disk, and the screen says so until a fix is written again. The next fix is
        // gated against the last one that was; the journal's tail is left as it was.
        val written = write { journal.append(entry) }
        if (written) walk.apply(entry)
        if (written || !storageFull) {
            storageFull = !written
            publish()
        }
    }

    /**
     * A fix while the walk is paused by itself: held, until the hiker has walked on. The walk then
     * resumes from their first step away and takes in the ground since. A resume the disk will not
     * take is tried again at the next fix, with that ground still held.
     */
    private suspend fun waitForDeparture(walk: WatchRecordingSession, fix: LocationFix, receivedAt: Long) {
        if (!autoPauseSwitch.isOn()) {
            // In a turn of its own: it stops the fixes, and with them the collector this runs in.
            act { if (session === walk && walk.isAutoPaused) pauseNow(walk, receivedAt) }
            return
        }
        val departure = autoPause.hold(fix, receivedAt) ?: return
        val entry = walk.resumeEntry(departure.sinceEpochMillis, clock.mark())
        val isResumed = entry != null && writeUnwrittenPauses() && append(entry) && walk.apply(entry)
        if (isResumed) {
            autoPause.reset()
            // Before the ground since is taken in: it may hold the next stop.
            publish()
            tapper.tap(RecordingTap.RESUMED)
            departure.walkedAway.forEach { take(walk, it.fix, it.receivedAtEpochMillis) }
        }
        publish()
    }

    /**
     * Asks about a stop once more when it would be long enough to be one: under a cliff or indoors
     * no further fix may come to ask with.
     */
    private fun scheduleStopCheck(walk: WatchRecordingSession) {
        val dueInMillis = (autoPause.decisionEpochMillis ?: return) - clock.nowEpochMillis()
        if (stopCheck != null || dueInMillis <= 0L) return
        val generation = fixesGeneration
        stopCheck = scope.launch {
            delay(dueInMillis)
            mutex.withLock {
                if (session !== walk || fixesGeneration != generation) return@withLock
                stopCheck = null
                val stoppedAt = if (autoPauseSwitch.isOn()) autoPause.tick(clock.nowEpochMillis()) else null
                if (stoppedAt != null) pauseByItself(walk, stoppedAt) else scheduleStopCheck(walk)
            }
        }
    }

    private suspend fun onLocationEnded(walk: WatchRecordingSession, generation: Long) {
        mutex.withLock {
            try {
                if (session !== walk || fixesGeneration != generation) return
                // This runs in the collector that ended, which pausing must not cancel.
                fixes = null
                pauseNow(walk, clock.nowEpochMillis(), forLocation = true)
            } finally {
                sender.hold(queueHold())
            }
        }
    }

    private fun publish() {
        val walk = session ?: return
        val now = clock.nowEpochMillis()
        mutableState.value = WatchRecordingState.Active(
            walkId = walk.walkId,
            clock = WatchWalkClock(
                activeMillisAtAnchor = walk.activeMillisAt(now),
                anchorEpochMillis = now,
                isRunning = !walk.isPaused
            ),
            distanceMeters = walk.distanceMeters,
            distanceUnit = units.current(),
            climbMeters = walk.climbMeters,
            averageSpeedMps = walk.averageSpeedMps,
            trailName = walk.trailName,
            hasFix = walk.hasFixSinceResume,
            isAutoPaused = walk.isAutoPaused,
            serviceRefused = pausedForService,
            locationUnavailable = pausedForLocation,
            storageFull = storageFull
        )
    }

    /** Runs [block] on the disk's dispatcher; `false` when it failed. */
    private suspend fun write(block: () -> Unit): Boolean = writeValue(block) != null

    /** Runs [block] on the disk's dispatcher; `null` when it failed. */
    private suspend fun <T> writeValue(block: () -> T): T? = withContext(ioDispatcher) {
        try {
            block()
        } catch (_: IOException) {
            null
        }
    }

    /** What the recording service said since it was last started. */
    private enum class ServiceAnswer { AWAITED, RUNNING, REFUSED }

    private companion object {
        /** The phone's silence that reads as nothing recording, and a second to spare. */
        const val PHONE_CHECK_TIMEOUT_MILLIS = 6_000L

        /** How often a pause the full storage would not take is tried again, while the watch is awake. */
        const val PAUSE_RETRY_MILLIS = 15_000L
    }
}
