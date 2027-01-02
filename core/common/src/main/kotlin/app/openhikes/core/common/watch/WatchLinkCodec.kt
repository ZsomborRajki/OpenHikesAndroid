package app.openhikes.core.common.watch

import app.openhikes.core.model.WatchCommandOutcome
import app.openhikes.core.model.WatchCommandRefusal
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.model.WatchPhoneSettings
import app.openhikes.core.model.WatchRecordingAction
import app.openhikes.core.model.WatchRecordingCommand
import app.openhikes.core.model.WatchTrail
import app.openhikes.core.model.WatchTrailMessage
import app.openhikes.core.model.WatchTrailPackaging
import app.openhikes.core.model.WatchTrailReceipt
import app.openhikes.core.model.WatchTrailShelf
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Where each phone-to-watch message goes, and the capabilities each app declares in
 * `res/values/wear.xml` so the other can find it.
 *
 * Which path a payload takes is a decision:
 * - [RECORDING] is the phone's push: latest wins, and a push to a watch out of reach is dropped
 *   rather than queued, because a late reading is a wrong one.
 * - [COMMAND] and [COMMAND_OUTCOME] are a press and its answer, matched on the command id. A press
 *   has no fallback: a button delivered late is worse than none.
 * - [RECORDING_REQUEST] is the watch asking for the current reading and opening its watching lease.
 * - [TRAIL] is a trail sent from the phone's hike screen, whole in one message, answered by
 *   [TRAIL_RECEIVED] so the phone says it arrived only when it did.
 * - [TRAIL_CHECK] is the watch naming the trails it keeps and the revision of each; the phone
 *   answers with a newer [TRAIL] for one that changed and [TRAIL_GONE] for those it no longer has.
 * - [TRAIL_CHECK_REQUEST] is the phone asking the watch for that check: soon after a hike's name or line
 *   changed or a hike was deleted, and as its app first comes on screen. It names no hike. Like every
 *   path from the phone it starts a watch app that is not running, which answers from the background; a
 *   watch app from before it ignores it, and checks as its app opens and as the phone comes back in reach.
 * - [WALK_OFFER] and [WALK_CHUNK] carry a hike recorded on the watch to the phone in pieces, each
 *   answered on [WALK_ANSWER] ([app.openhikes.core.model.WatchWalkTransfer]); [WALK_REQUEST] is
 *   the phone asking the watch to offer what it keeps. The phone receives [WALK_OFFER] and
 *   [WALK_CHUNK] even while OpenHikes is not running: its manifest listens for them.
 * - [TRAIL_MAP_REQUEST] is the watch asking for pictures of the map along a trail it keeps
 *   ([app.openhikes.core.model.WatchTrailMap]), and [TRAIL_MAP_PICTURE] the phone's answer, one
 *   picture in each message ([WatchTrailMapCodec]). The phone's manifest listens for the request
 *   too, so the map can follow a trail whose phone app has since closed.
 * - [SETTINGS] is the phone telling the watch which of its settings count there too: Auto-Pause,
 *   Junction Warnings, and the unit it shows distances in ([app.openhikes.core.model.WatchPhoneSettings]).
 *   Sent as the phone app starts, when one of them changes, and at every [RECORDING_REQUEST],
 *   [TRAIL_RECEIVED], [TRAIL_CHECK] and [WALK_OFFER], so one missed out of reach is made up for. A path
 *   of its own rather than a field of [RECORDING], because a reading also starts and ends the phone's
 *   hike on the watch.
 */
object WatchLinkPaths {
    private const val ROOT = "/openhikes/watch/v1"
    const val RECORDING = "$ROOT/recording"
    const val RECORDING_REQUEST = "$ROOT/recording/request"
    const val COMMAND = "$ROOT/command"
    const val COMMAND_OUTCOME = "$ROOT/command/outcome"
    const val TRAIL = "$ROOT/trail"
    const val TRAIL_RECEIVED = "$ROOT/trail/received"
    const val TRAIL_CHECK = "$ROOT/trail/check"
    const val TRAIL_CHECK_REQUEST = "$ROOT/trail/check/request"
    const val TRAIL_GONE = "$ROOT/trail/gone"
    const val TRAIL_MAP_REQUEST = "$ROOT/trail/map/request"
    const val TRAIL_MAP_PICTURE = "$ROOT/trail/map/picture"
    const val WALK_OFFER = "$ROOT/walk/offer"
    const val WALK_CHUNK = "$ROOT/walk/chunk"
    const val WALK_ANSWER = "$ROOT/walk/answer"
    const val WALK_REQUEST = "$ROOT/walk/request"
    const val SETTINGS = "$ROOT/settings"

    /** Declared by the phone app. */
    const val PHONE_CAPABILITY = "openhikes_phone_recording"

    /** Declared by the watch app. */
    const val WATCH_CAPABILITY = "openhikes_watch_recording_mirror"
}

/**
 * Strict schema-v1 JSON codec for the link's payloads, with one function pair for each. Only the
 * pictures of a trail's map ([WatchTrailMapCodec]) and the walks recorded on the watch
 * ([WatchWalkTransferCodec]) have a codec of their own.
 *
 * Rejects unsupported schema versions, unknown states and actions, non-finite or negative figures,
 * blank command ids, and oversized payloads, so a message from a mismatched app version is
 * ignored instead of drawn.
 */
@Suppress("TooManyFunctions")
object WatchLinkCodec {
    private const val MAX_PAYLOAD_BYTES = 4 * 1024

    /**
     * A trail's message, under the Data Layer's 100 KB message cap with room to spare. A packed
     * trail of [WatchTrailPackaging.POINT_BUDGET] points and [WatchTrail.JUNCTION_BUDGET]
     * junctions encodes in well under this (see `WatchLinkCodecTest`).
     */
    const val MAX_TRAIL_PAYLOAD_BYTES = 96 * 1024
    private const val SCHEMA_VERSION = 1

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encodeRecording(recording: WatchPhoneRecording): ByteArray = encode(recording.toWire())

    fun decodeRecording(payload: ByteArray): WatchPhoneRecording? = decode<RecordingWire>(payload)?.toModel()

    fun encodeCommand(command: WatchRecordingCommand): ByteArray = encode(
        CommandWire(
            schemaVersion = WatchRecordingCommand.SCHEMA_VERSION,
            id = command.id,
            action = command.action.wireKey,
            recordingToken = command.recordingToken
        )
    )

    fun decodeCommand(payload: ByteArray): WatchRecordingCommand? = decode<CommandWire>(payload)?.let { wire ->
        val action = WatchRecordingAction.fromWireKey(wire.action)
        val valid = wire.schemaVersion == WatchRecordingCommand.SCHEMA_VERSION &&
            wire.id.isNotBlank() &&
            isValidToken(wire.recordingToken)
        if (valid && action != null) {
            WatchRecordingCommand(id = wire.id, action = action, recordingToken = wire.recordingToken)
        } else {
            null
        }
    }

    /**
     * A kept Stop ([WatchCommandRefusal.KEPT_UNSAVED]) goes as [WatchCommandRefusal.RECORDING_CHANGED]
     * with `keptUnsaved` set: a watch from before that refusal ignores the field it does not know
     * and says the hike has ended on the phone, which is true, rather than throw the whole answer
     * away and say the phone could not be reached. A watch that knows it reads the kept refusal.
     */
    fun encodeOutcome(outcome: WatchCommandOutcome): ByteArray {
        val kept = outcome.refusal == WatchCommandRefusal.KEPT_UNSAVED
        return encode(
            OutcomeWire(
                schemaVersion = WatchCommandOutcome.SCHEMA_VERSION,
                commandId = outcome.commandId,
                refusal = if (kept) WatchCommandRefusal.RECORDING_CHANGED.wireKey else outcome.refusal?.wireKey,
                recording = outcome.recording.toWire(),
                keptUnsaved = kept
            )
        )
    }

    fun decodeOutcome(payload: ByteArray): WatchCommandOutcome? = decode<OutcomeWire>(payload)?.let { wire ->
        val recording = wire.recording.toModel()
        val refusal = wire.refusal?.let(WatchCommandRefusal::fromWireKey)?.let { sent ->
            if (wire.keptUnsaved && sent == WatchCommandRefusal.RECORDING_CHANGED) {
                WatchCommandRefusal.KEPT_UNSAVED
            } else {
                sent
            }
        }
        val valid = wire.schemaVersion == WatchCommandOutcome.SCHEMA_VERSION &&
            wire.commandId.isNotBlank() &&
            (wire.refusal == null || refusal != null)
        if (valid && recording != null) {
            WatchCommandOutcome(commandId = wire.commandId, recording = recording, refusal = refusal)
        } else {
            null
        }
    }

    /** The trail, or `null` when it would not fit in one message ([MAX_TRAIL_PAYLOAD_BYTES]). */
    fun encodeTrail(trail: WatchTrail, isRefresh: Boolean = false): ByteArray? =
        encode(trail.toWire(isRefresh)).takeIf { it.size <= MAX_TRAIL_PAYLOAD_BYTES }

    fun decodeTrail(payload: ByteArray): WatchTrailMessage? = if (payload.size > MAX_TRAIL_PAYLOAD_BYTES) {
        null
    } else {
        runCatching { json.decodeFromString<TrailWire>(payload.decodeToString()) }.getOrNull()?.let { wire ->
            wire.toModel()?.let { WatchTrailMessage(trail = it, isRefresh = wire.isRefresh) }
        }
    }

    fun encodeTrailReceipt(receipt: WatchTrailReceipt): ByteArray = encode(
        TrailReceiptWire(schemaVersion = SCHEMA_VERSION, hikeId = receipt.hikeId, revision = receipt.revision)
    )

    fun decodeTrailReceipt(payload: ByteArray): WatchTrailReceipt? = decode<TrailReceiptWire>(payload)?.let { wire ->
        val valid = wire.schemaVersion == SCHEMA_VERSION && isValidId(wire.hikeId) && isValidId(wire.revision)
        if (valid) WatchTrailReceipt(hikeId = wire.hikeId, revision = wire.revision) else null
    }

    fun encodeTrailCheck(held: List<WatchTrailReceipt>): ByteArray = encode(
        TrailCheckWire(
            schemaVersion = SCHEMA_VERSION,
            held = held.take(WatchTrailShelf.CAPACITY).map { TrailReceiptWire(SCHEMA_VERSION, it.hikeId, it.revision) }
        )
    )

    fun decodeTrailCheck(payload: ByteArray): List<WatchTrailReceipt>? = decode<TrailCheckWire>(payload)?.let { wire ->
        val valid = wire.schemaVersion == SCHEMA_VERSION &&
            wire.held.size <= WatchTrailShelf.CAPACITY &&
            wire.held.all { isValidId(it.hikeId) && isValidId(it.revision) }
        if (valid) wire.held.map { WatchTrailReceipt(it.hikeId, it.revision) } else null
    }

    fun encodeTrailCheckRequest(): ByteArray = encode(RequestWire(schemaVersion = SCHEMA_VERSION))

    fun isTrailCheckRequest(payload: ByteArray): Boolean = decode<RequestWire>(payload)?.schemaVersion == SCHEMA_VERSION

    fun encodeTrailsGone(hikeIds: List<String>): ByteArray =
        encode(TrailsGoneWire(schemaVersion = SCHEMA_VERSION, hikeIds = hikeIds.take(WatchTrailShelf.CAPACITY)))

    fun decodeTrailsGone(payload: ByteArray): List<String>? = decode<TrailsGoneWire>(payload)?.let { wire ->
        val valid = wire.schemaVersion == SCHEMA_VERSION &&
            wire.hikeIds.size <= WatchTrailShelf.CAPACITY &&
            wire.hikeIds.all(::isValidId)
        if (valid) wire.hikeIds else null
    }

    fun encodeRecordingRequest(): ByteArray = encode(RequestWire(schemaVersion = SCHEMA_VERSION))

    fun isRecordingRequest(payload: ByteArray): Boolean = decode<RequestWire>(payload)?.schemaVersion == SCHEMA_VERSION

    /**
     * The phone's switches that the watch's own recordings and the trails it follows go by, and the unit
     * it draws every figure in. A watch app from before one of them ignores the field it does not know.
     */
    fun encodeSettings(settings: WatchPhoneSettings): ByteArray = encode(
        SettingsWire(
            schemaVersion = SCHEMA_VERSION,
            autoPauseEnabled = settings.autoPauseEnabled,
            junctionWarningsEnabled = settings.junctionWarningsEnabled,
            distanceUnit = settings.distanceUnit?.toWire()
        )
    )

    /** A setting the phone does not say, or says in words this app does not know, costs that one alone. */
    fun decodeSettings(payload: ByteArray): WatchPhoneSettings? =
        decode<SettingsWire>(payload)?.takeIf { it.schemaVersion == SCHEMA_VERSION }?.let { wire ->
            WatchPhoneSettings(
                autoPauseEnabled = wire.autoPauseEnabled,
                junctionWarningsEnabled = wire.junctionWarningsEnabled,
                distanceUnit = wire.distanceUnit?.let(::distanceUnitFromWire)
            )
        }

    private inline fun <reified T> encode(value: T): ByteArray = json.encodeToString(value).encodeToByteArray()

    private inline fun <reified T> decode(payload: ByteArray): T? = if (payload.size > MAX_PAYLOAD_BYTES) {
        null
    } else {
        runCatching { json.decodeFromString<T>(payload.decodeToString()) }.getOrNull()
    }
}

private fun WatchPhoneRecording.toWire(): RecordingWire = RecordingWire(
    schemaVersion = WatchPhoneRecording.SCHEMA_VERSION,
    state = state.wireKey,
    elapsedSeconds = elapsedSeconds,
    distanceMeters = distanceMeters,
    distanceUnit = distanceUnit.toWire(),
    trailName = trailName,
    isTrailNameStale = isTrailNameStale,
    isAutoPaused = isAutoPaused,
    updatedAtEpochMillis = updatedAtEpochMillis,
    recordingToken = recordingToken,
    recordingEnded = recordingEnded
)

private fun RecordingWire.toModel(): WatchPhoneRecording? {
    val resolvedState = WatchPhoneRecordingState.fromWireKey(state)
    val unit = distanceUnitFromWire(distanceUnit)
    val valid = schemaVersion == WatchPhoneRecording.SCHEMA_VERSION &&
        elapsedSeconds.isFinite() &&
        elapsedSeconds >= 0.0 &&
        distanceMeters.isFinite() &&
        distanceMeters >= 0.0 &&
        isValidToken(recordingToken)
    return if (valid && resolvedState != null && unit != null) {
        WatchPhoneRecording(
            state = resolvedState,
            elapsedSeconds = elapsedSeconds,
            distanceMeters = distanceMeters,
            distanceUnit = unit,
            trailName = trailName?.takeIf(String::isNotBlank),
            isTrailNameStale = isTrailNameStale,
            isAutoPaused = isAutoPaused,
            updatedAtEpochMillis = updatedAtEpochMillis,
            recordingToken = recordingToken,
            recordingEnded = recordingEnded && !resolvedState.isActive
        )
    } else {
        null
    }
}

private fun isValidId(id: String): Boolean = id.isNotBlank() && id.length <= MAX_TOKEN_CHARACTERS

/** A recording token is optional, but never blank or longer than an id needs. */
private fun isValidToken(token: String?): Boolean =
    token == null || (token.isNotBlank() && token.length <= MAX_TOKEN_CHARACTERS)

private const val MAX_TOKEN_CHARACTERS = 128

@Serializable
private data class RecordingWire(
    val schemaVersion: Int,
    val state: String,
    val elapsedSeconds: Double,
    val distanceMeters: Double,
    val distanceUnit: String,
    val trailName: String? = null,
    val isTrailNameStale: Boolean = false,
    val isAutoPaused: Boolean = false,
    val updatedAtEpochMillis: Long,
    val recordingToken: String? = null,
    val recordingEnded: Boolean = false
)

@Serializable
private data class CommandWire(
    val schemaVersion: Int,
    val id: String,
    val action: String,
    val recordingToken: String? = null
)

@Serializable
private data class OutcomeWire(
    val schemaVersion: Int,
    val commandId: String,
    val refusal: String? = null,
    val recording: RecordingWire,
    /** Read with [refusal] `recordingChanged` as the kept refusal; see [WatchLinkCodec.encodeOutcome]. */
    val keptUnsaved: Boolean = false
)

@Serializable
private data class RequestWire(val schemaVersion: Int)

@Serializable
private data class SettingsWire(
    val schemaVersion: Int,
    val autoPauseEnabled: Boolean,
    val junctionWarningsEnabled: Boolean? = null,
    val distanceUnit: String? = null
)

@Serializable
private data class TrailReceiptWire(val schemaVersion: Int, val hikeId: String, val revision: String)

@Serializable
private data class TrailCheckWire(val schemaVersion: Int, val held: List<TrailReceiptWire>)

@Serializable
private data class TrailsGoneWire(val schemaVersion: Int, val hikeIds: List<String>)
