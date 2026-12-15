package app.openhikes.core.common.watch

import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchCommandOutcome
import app.openhikes.core.model.WatchCommandRefusal
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.model.WatchRecordingAction
import app.openhikes.core.model.WatchRecordingCommand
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
 */
object WatchLinkPaths {
    private const val ROOT = "/openhikes/watch/v1"
    const val RECORDING = "$ROOT/recording"
    const val RECORDING_REQUEST = "$ROOT/recording/request"
    const val COMMAND = "$ROOT/command"
    const val COMMAND_OUTCOME = "$ROOT/command/outcome"

    /** Declared by the phone app. */
    const val PHONE_CAPABILITY = "openhikes_phone_recording"

    /** Declared by the watch app. */
    const val WATCH_CAPABILITY = "openhikes_watch_recording_mirror"
}

/**
 * Strict schema-v1 JSON codec for every phone-to-watch payload. The only encoder and decoder of
 * the link, with one function pair per payload.
 *
 * Rejects unsupported schema versions, unknown states and actions, non-finite or negative figures,
 * blank command ids, and oversized payloads, so a message from a mismatched app version is
 * ignored instead of drawn.
 */
object WatchLinkCodec {
    private const val MAX_PAYLOAD_BYTES = 4 * 1024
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

    fun encodeOutcome(outcome: WatchCommandOutcome): ByteArray = encode(
        OutcomeWire(
            schemaVersion = WatchCommandOutcome.SCHEMA_VERSION,
            commandId = outcome.commandId,
            refusal = outcome.refusal?.wireKey,
            recording = outcome.recording.toWire()
        )
    )

    fun decodeOutcome(payload: ByteArray): WatchCommandOutcome? = decode<OutcomeWire>(payload)?.let { wire ->
        val recording = wire.recording.toModel()
        val refusal = wire.refusal?.let(WatchCommandRefusal::fromWireKey)
        val valid = wire.schemaVersion == WatchCommandOutcome.SCHEMA_VERSION &&
            wire.commandId.isNotBlank() &&
            (wire.refusal == null || refusal != null)
        if (valid && recording != null) {
            WatchCommandOutcome(commandId = wire.commandId, recording = recording, refusal = refusal)
        } else {
            null
        }
    }

    fun encodeRecordingRequest(): ByteArray = encode(RequestWire(schemaVersion = SCHEMA_VERSION))

    fun isRecordingRequest(payload: ByteArray): Boolean = decode<RequestWire>(payload)?.schemaVersion == SCHEMA_VERSION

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
    distanceUnit = when (distanceUnit) {
        DistanceUnit.METRIC -> UNIT_METRIC
        DistanceUnit.IMPERIAL -> UNIT_IMPERIAL
    },
    trailName = trailName,
    isTrailNameStale = isTrailNameStale,
    isAutoPaused = isAutoPaused,
    updatedAtEpochMillis = updatedAtEpochMillis,
    recordingToken = recordingToken
)

private fun RecordingWire.toModel(): WatchPhoneRecording? {
    val resolvedState = WatchPhoneRecordingState.fromWireKey(state)
    val unit = when (distanceUnit) {
        UNIT_METRIC -> DistanceUnit.METRIC
        UNIT_IMPERIAL -> DistanceUnit.IMPERIAL
        else -> null
    }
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
            recordingToken = recordingToken
        )
    } else {
        null
    }
}

/** A recording token is optional, but never blank or longer than an id needs. */
private fun isValidToken(token: String?): Boolean =
    token == null || (token.isNotBlank() && token.length <= MAX_TOKEN_CHARACTERS)

private const val MAX_TOKEN_CHARACTERS = 128
private const val UNIT_METRIC = "metric"
private const val UNIT_IMPERIAL = "imperial"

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
    val recordingToken: String? = null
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
    val recording: RecordingWire
)

@Serializable
private data class RequestWire(val schemaVersion: Int)
