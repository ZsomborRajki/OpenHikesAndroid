package app.openhikes.wear.link

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.common.watch.WearableMessageLink
import app.openhikes.core.model.HeldPhoneRecording
import app.openhikes.core.model.WatchCommandAnswer
import app.openhikes.core.model.WatchMirrorPublication
import app.openhikes.core.model.WatchPhoneLinkState
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.core.model.WatchRecordingAction
import app.openhikes.core.model.WatchRecordingCommand
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The watch's half of the phone-recording mirror: the one [WatchPhoneLinkState] every surface on
 * the watch draws from, fed by the phone's pushes and driven by the hiker's presses.
 *
 * Holds no recording of its own. The decisions (which reading wins, which answer ends a wait, when
 * a reading expires) are [WatchPhoneLinkState]'s; this sends, listens, and keeps time.
 */
@Singleton
class PhoneRecordingRepository @Inject constructor(
    private val link: WearableMessageLink,
    private val clock: OpenHikesClock,
    @ApplicationScope private val scope: CoroutineScope
) {
    private val lock = Any()
    private val mutableState = MutableStateFlow(WatchPhoneLinkState())
    private var silenceJob: Job? = null
    private var expiryJob: Job? = null
    private var commandJob: Job? = null
    private var commandJobId: String? = null
    private var commandDeadline = 0L
    private var lastRequestAtMonotonicMillis: Long? = null

    /** Numbers the asks: only what comes of the last one ends the wait for an answer. Under [lock]. */
    private var lastRequest = 0

    // Kept through expiry and disconnection, with each phone using its own clock.
    private val readingOrder = mutableMapOf<String, ReadingOrder>()
    private var heldPhone: String? = null

    private class ReadingOrder {
        var latestActiveAt = Long.MIN_VALUE
        private var latestEndAt = Long.MIN_VALUE

        fun isStaleStop(reading: WatchPhoneRecording): Boolean =
            reading.recordingEnded && reading.updatedAtEpochMillis < latestActiveAt

        fun recordEnd(at: Long): Boolean {
            if (at < latestActiveAt || at <= latestEndAt) return false
            latestEndAt = at
            return true
        }
    }

    val state: StateFlow<WatchPhoneLinkState> = mutableState.asStateFlow()

    /**
     * Asks the phone for its current reading, which also tells it the watch is looking. A phone in
     * reach with nothing recording may not answer at all (its app need not be running), so a
     * silence of [SILENCE_TIMEOUT_MILLIS] reads as nothing recording.
     *
     * The ask is out as soon as this returns ([WatchPhoneLinkState.isAwaitingAnswer]), before the
     * phone is looked up, so a Start tapped meanwhile waits for it too.
     */
    fun requestReading(): Job {
        val request = synchronized(lock) {
            val now = clock.monotonicMillis()
            lastRequestAtMonotonicMillis = now
            silenceJob?.cancel()
            mutableState.value = mutableState.value.checking(now)
            ++lastRequest
        }
        return scope.launch {
            val phones = link.nearbyPeers(WatchLinkPaths.PHONE_CAPABILITY)
            val asked = phones.isNotEmpty() &&
                phones
                    .map { link.send(it, WatchLinkPaths.RECORDING_REQUEST, WatchLinkCodec.encodeRecordingRequest()) }
                    .any { it }
            synchronized(lock) {
                when {
                    // A later ask speaks for this one too.
                    request != lastRequest -> Unit
                    asked -> {
                        mutableState.value = mutableState.value.phoneFound()
                        silenceJob = scope.launch { endInSilence(request) }
                    }
                    else -> phoneLost()
                }
            }
        }
    }

    private suspend fun endInSilence(request: Int) {
        delay(SILENCE_TIMEOUT_MILLIS)
        mutate { if (request == lastRequest) it.silent(clock.monotonicMillis()) else it }
    }

    /**
     * What the phone last answered, once no ask is out: waits for the answer under way, or for the
     * silence that counts as one, for up to [timeoutMillis]. A hike the phone is known to record is
     * given at once. Still [WatchPhoneLinkState.isAwaitingAnswer] when neither came in time.
     */
    suspend fun awaitAnswer(timeoutMillis: Long): WatchPhoneLinkState {
        withTimeoutOrNull(timeoutMillis) {
            state.first { !it.isAwaitingAnswer || it.display is WatchPhoneRecordingDisplay.Active }
        }
        return state.value
    }

    /** Asks again only when the last ask is older than the phone's watching lease renewal. */
    fun requestReadingIfQuiet() {
        val last = synchronized(lock) { lastRequestAtMonotonicMillis }
        if (last == null || clock.monotonicMillis() - last >= WatchMirrorPublication.WATCH_REQUEST_INTERVAL_MILLIS) {
            requestReading()
        }
    }

    /** Applies a message and reports a new recording end from a push. */
    fun receive(message: WearableMessage): Boolean {
        val now = clock.monotonicMillis()
        return when (message.path) {
            WatchLinkPaths.RECORDING -> WatchLinkCodec.decodeRecording(message.payload)?.let { reading ->
                val ended = synchronized(lock) {
                    val phone = message.sourceNodeId
                    val order = readingOrder.getOrPut(phone) { ReadingOrder() }
                    // A late stop must not restore an idle mirror cleared by expiry or link loss.
                    if (order.isStaleStop(reading)) return false
                    val previous = mutableState.value
                    val previousOnThisPhone = previous.held.takeIf { heldPhone == phone }
                    val next = previous.received(reading, now)
                    val accepted = next.held?.recording === reading
                    publishReading(next, reading, phone)
                    reading.signalsEnd(previousOnThisPhone, accepted) && order.recordEnd(reading.updatedAtEpochMillis)
                }
                scheduleExpiry()
                ended
            } ?: false

            WatchLinkPaths.COMMAND_OUTCOME -> {
                WatchLinkCodec.decodeOutcome(message.payload)?.let { outcome ->
                    synchronized(lock) {
                        val isPending = mutableState.value.wait.pending?.id == outcome.commandId &&
                            commandJobId == outcome.commandId
                        if (isPending && now >= commandDeadline) {
                            endUndelivered(outcome.commandId)
                        }
                        val next = mutableState.value.answered(WatchCommandAnswer.Answered(outcome), now)
                        publishReading(next, outcome.recording, message.sourceNodeId)
                        if (isPending && commandJobId == outcome.commandId) {
                            commandJob?.cancel()
                            commandJob = null
                            commandJobId = null
                        }
                    }
                    scheduleExpiry()
                }
                false
            }

            else -> false
        }
    }

    /** Updates the mirror and remembers the latest active reading, under [lock]. */
    private fun publishReading(next: WatchPhoneLinkState, reading: WatchPhoneRecording, phone: String) {
        if (next.held?.recording === reading) {
            heldPhone = phone
            if (reading.isActive) {
                val order = readingOrder.getOrPut(phone) { ReadingOrder() }
                order.latestActiveAt = maxOf(order.latestActiveAt, reading.updatedAtEpochMillis)
            }
        }
        mutableState.value = next
    }

    fun phoneReachabilityChanged(isReachable: Boolean) {
        if (isReachable) requestReading() else phoneLost()
    }

    /**
     * The hiker pressed [action] on the recording named by [recordingToken]. Returns `null` while
     * another press waits. A press that is not answered within [COMMAND_TIMEOUT_MILLIS] of the tap
     * ends as undelivered and is never retried.
     *
     * The deadline is taken at the tap and kept by a timer of its own, so a stalled peer lookup or
     * send never holds the controls past it. A command is handed to the link only while it is still
     * the pending one and its deadline has not passed, checked under the same lock that ends the
     * wait on loss or timeout, so a press that has stopped waiting is never sent.
     */
    fun press(action: WatchRecordingAction, recordingToken: String?): Job? {
        val job = synchronized(lock) {
            val current = mutableState.value
            val (wait, command) = current.wait.press(
                action = action,
                id = UUID.randomUUID().toString(),
                recordingToken = recordingToken
            ) ?: return null
            val deadline = clock.monotonicMillis() + COMMAND_TIMEOUT_MILLIS
            mutableState.value = current.copy(wait = wait)
            commandJob?.cancel()
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    coroutineScope {
                        launch {
                            delay((deadline - clock.monotonicMillis()).coerceAtLeast(0L))
                            endUndelivered(command.id)
                        }
                        deliver(command, deadline)
                    }
                } finally {
                    clearCommandJob(command.id)
                }
            }.also { launched ->
                commandJob = launched
                commandJobId = command.id
                commandDeadline = deadline
            }
        }
        job.start()
        return job
    }

    /** The recording the held reading is of, as the phone named it. */
    fun currentRecordingToken(): String? = mutableState.value.held?.recording?.recordingToken

    /** A tile button whose meaning was lost with its process: say so rather than ignore it. */
    fun staleTap() {
        mutate { it.copy(wait = it.wait.staleTap()) }
    }

    fun acknowledgeRefusal() {
        mutate { it.copy(wait = it.wait.acknowledgeRefusal()) }
    }

    /** Finds the phone and hands it [command]; the wait itself ends on the answer, loss, or timer. */
    private suspend fun deliver(command: WatchRecordingCommand, deadline: Long) = coroutineScope {
        val phone = link.nearbyPeers(WatchLinkPaths.PHONE_CAPABILITY).firstOrNull()
        if (phone == null) {
            endUndelivered(command.id)
            return@coroutineScope
        }
        val payload = WatchLinkCodec.encodeCommand(command)
        val sending = synchronized(lock) {
            if (mutableState.value.wait.pending?.id != command.id || clock.monotonicMillis() >= deadline) {
                return@coroutineScope
            }
            // Undispatched, so the link takes the message before the lock is released (see
            // WearableMessageLink.send), never after a loss or timeout that ended this wait.
            async(start = CoroutineStart.UNDISPATCHED) {
                link.send(phone, WatchLinkPaths.COMMAND, payload)
            }
        }
        if (!sending.await()) endUndelivered(command.id)
    }

    /** Ends the wait for [commandId], if it is still the pending press, as never heard back. */
    private fun endUndelivered(commandId: String) {
        synchronized(lock) {
            if (mutableState.value.wait.pending?.id != commandId) return
            mutableState.value =
                mutableState.value.answered(WatchCommandAnswer.Undelivered(commandId), clock.monotonicMillis())
            if (commandJobId == commandId) {
                commandJob?.cancel()
                commandJob = null
                commandJobId = null
            }
        }
    }

    private fun clearCommandJob(commandId: String) {
        synchronized(lock) {
            if (commandJobId == commandId) {
                commandJob = null
                commandJobId = null
            }
        }
    }

    private fun phoneLost() {
        synchronized(lock) {
            silenceJob?.cancel()
            expiryJob?.cancel()
            commandJob?.cancel()
            commandJob = null
            commandJobId = null
            mutableState.value = mutableState.value.phoneLost()
        }
    }

    private fun scheduleExpiry() {
        expiryJob?.cancel()
        expiryJob = scope.launch {
            delay(HeldPhoneRecording.EXPIRY_MILLIS)
            mutate { it.expiredAt(clock.monotonicMillis()) }
        }
    }

    private inline fun mutate(transform: (WatchPhoneLinkState) -> WatchPhoneLinkState) {
        synchronized(lock) { mutableState.value = transform(mutableState.value) }
    }

    companion object {
        const val SILENCE_TIMEOUT_MILLIS: Long = 5_000L
        const val COMMAND_TIMEOUT_MILLIS: Long = 10_000L
    }
}

/**
 * A plain idle push from an older phone can show a stop when it replaces an active reading.
 * A marked stop also works from cold or after an idle reply.
 */
private fun WatchPhoneRecording.signalsEnd(previous: HeldPhoneRecording?, accepted: Boolean): Boolean =
    !isActive && (recordingEnded || (accepted && previous?.recording?.isActive == true))
