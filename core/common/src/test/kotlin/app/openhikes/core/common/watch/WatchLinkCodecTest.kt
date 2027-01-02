package app.openhikes.core.common.watch

import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchCommandOutcome
import app.openhikes.core.model.WatchCommandRefusal
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.model.WatchPhoneSettings
import app.openhikes.core.model.WatchRecordingAction
import app.openhikes.core.model.WatchRecordingCommand
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Test

class WatchLinkCodecTest {
    private val recording = WatchPhoneRecording(
        state = WatchPhoneRecordingState.PAUSED,
        elapsedSeconds = 3_723.5,
        distanceMeters = 8_412.25,
        distanceUnit = DistanceUnit.IMPERIAL,
        trailName = "Rinnkendlsteig",
        isTrailNameStale = true,
        isAutoPaused = true,
        updatedAtEpochMillis = 1_781_510_400_000L
    )

    @Test
    fun recordingRoundTripsEveryFigure() {
        assertThat(WatchLinkCodec.decodeRecording(WatchLinkCodec.encodeRecording(recording))).isEqualTo(recording)
    }

    @Test
    fun aStoppedPushUsesAnOptionalFieldOnTheExistingSchema() {
        val stopped = WatchPhoneRecording.idle(atEpochMillis = 123L).copy(recordingEnded = true)
        val payload = WatchLinkCodec.encodeRecording(stopped)
        val legacyPayload = payload.decodeToString().replace(",\"recordingEnded\":true", "").encodeToByteArray()

        assertThat(WatchLinkCodec.decodeRecording(payload)).isEqualTo(stopped)
        assertThat(WatchLinkCodec.decodeRecording(legacyPayload)).isEqualTo(stopped.copy(recordingEnded = false))
    }

    @Test
    fun commandAndOutcomeRoundTrip() {
        val command = WatchRecordingCommand(id = "press-1", action = WatchRecordingAction.STOP, recordingToken = "s-1")
        val outcome = WatchCommandOutcome(
            "press-1",
            recording.copy(recordingToken = "s-1"),
            WatchCommandRefusal.RECORDING_CHANGED
        )

        assertThat(WatchLinkCodec.decodeCommand(WatchLinkCodec.encodeCommand(command))).isEqualTo(command)
        assertThat(WatchLinkCodec.decodeOutcome(WatchLinkCodec.encodeOutcome(outcome))).isEqualTo(outcome)
        assertThat(WatchLinkCodec.decodeOutcome(WatchLinkCodec.encodeOutcome(outcome.copy(refusal = null))))
            .isEqualTo(outcome.copy(refusal = null))
    }

    @Test
    fun aBlankOrOversizedRecordingTokenIsRefused() {
        val blank = WatchRecordingCommand(id = "p", action = WatchRecordingAction.PAUSE, recordingToken = " ")
        val long = recording.copy(recordingToken = "x".repeat(129))

        assertThat(WatchLinkCodec.decodeCommand(WatchLinkCodec.encodeCommand(blank))).isNull()
        assertThat(WatchLinkCodec.decodeRecording(WatchLinkCodec.encodeRecording(long))).isNull()
    }

    @Test
    fun anAskForATrailCheckIsRecognizedAndNothingElseIs() {
        assertThat(WatchLinkCodec.isTrailCheckRequest(WatchLinkCodec.encodeTrailCheckRequest())).isTrue()
        assertThat(WatchLinkCodec.isTrailCheckRequest("""{"schemaVersion":2}""".encodeToByteArray())).isFalse()
        assertThat(WatchLinkCodec.isTrailCheckRequest("nope".encodeToByteArray())).isFalse()
    }

    @Test
    fun aRecordingRequestIsRecognizedAndNothingElseIs() {
        assertThat(WatchLinkCodec.isRecordingRequest(WatchLinkCodec.encodeRecordingRequest())).isTrue()
        assertThat(WatchLinkCodec.isRecordingRequest("""{"schemaVersion":2}""".encodeToByteArray())).isFalse()
        assertThat(WatchLinkCodec.isRecordingRequest("nope".encodeToByteArray())).isFalse()
    }

    @Test
    fun thePhonesSettingsRoundTripAndAMessageThatDoesNotSayTheSwitchesIsIgnored() {
        for (settings in listOf(
            WatchPhoneSettings(true, false, DistanceUnit.METRIC),
            WatchPhoneSettings(false, true, DistanceUnit.IMPERIAL),
            WatchPhoneSettings(true, null, null)
        )) {
            assertThat(WatchLinkCodec.decodeSettings(WatchLinkCodec.encodeSettings(settings))).isEqualTo(settings)
        }
        val later = """{"schemaVersion":1,"autoPauseEnabled":false,"junctionWarningsEnabled":true,""" +
            """"distanceUnit":"imperial","flying":true}"""
        assertThat(WatchLinkCodec.decodeSettings(later.encodeToByteArray()))
            .isEqualTo(WatchPhoneSettings(false, true, DistanceUnit.IMPERIAL))
        listOf("""{"schemaVersion":1}""", """{"schemaVersion":2,"autoPauseEnabled":false}""", "nope").forEach {
            assertThat(WatchLinkCodec.decodeSettings(it.encodeToByteArray())).isNull()
        }
    }

    /** A phone app from before Junction Warnings went to the watch: its Auto-Pause switch still counts. */
    @Test
    fun aPhoneThatDoesNotSayWhetherItWarnsOfJunctionsStillSaysTheRest() {
        val before = """{"schemaVersion":1,"autoPauseEnabled":false}"""
        assertThat(
            WatchLinkCodec.decodeSettings(before.encodeToByteArray())
        ).isEqualTo(WatchPhoneSettings(false, null, null))
    }

    /** A phone app from before the unit went to the watch, and one after a unit this app does not know. */
    @Test
    fun aPhoneWhoseUnitTheWatchCannotTellStillSaysTheRest() {
        val switches = """{"schemaVersion":1,"autoPauseEnabled":false,"junctionWarningsEnabled":true"""
        for (message in listOf(
            "$switches}",
            "$switches,\"distanceUnit\":null}",
            "$switches,\"distanceUnit\":\"li\"}"
        )) {
            assertThat(WatchLinkCodec.decodeSettings(message.encodeToByteArray()))
                .isEqualTo(WatchPhoneSettings(false, true, null))
        }
    }

    /** A watch app from before the unit reads the switches where they were and drops the field it does not know. */
    @Test
    fun aWatchFromBeforeTheUnitStillReadsTheSwitches() {
        val message = WatchLinkCodec.encodeSettings(WatchPhoneSettings(false, true, DistanceUnit.IMPERIAL))

        assertThat(previousWatchJson.decodeFromString<PreviousSettingsWire>(message.decodeToString()))
            .isEqualTo(PreviousSettingsWire(1, autoPauseEnabled = false, junctionWarningsEnabled = true))
    }

    @Test
    fun mismatchedVersionsAndUnknownValuesAreIgnored() {
        val valid = WatchLinkCodec.encodeRecording(recording).decodeToString()

        listOf(
            valid.replace("\"schemaVersion\":1", "\"schemaVersion\":2"),
            valid.replace("\"paused\"", "\"sprinting\""),
            valid.replace("\"imperial\"", "\"furlongs\""),
            valid.replace("8412.25", "-1.0"),
            valid.replace("3723.5", "NaN"),
            "{",
            ""
        ).forEach { raw ->
            assertThat(WatchLinkCodec.decodeRecording(raw.encodeToByteArray())).isNull()
        }
    }

    @Test
    fun blankIdsUnknownActionsAndTheWatchsOwnRefusalAreRejected() {
        assertThat(WatchLinkCodec.decodeCommand("""{"schemaVersion":1,"id":" ","action":"pause"}""".toByteArray()))
            .isNull()
        assertThat(WatchLinkCodec.decodeCommand("""{"schemaVersion":1,"id":"a","action":"start"}""".toByteArray()))
            .isNull()

        val outcome = WatchLinkCodec.encodeOutcome(WatchCommandOutcome("a", recording)).decodeToString()
        assertThat(outcome).contains("\"refusal\":null")
        val withUnknownRefusal = outcome.replace("\"refusal\":null", "\"refusal\":\"phoneUnreachable\"")
        assertThat(WatchLinkCodec.decodeOutcome(withUnknownRefusal.toByteArray())).isNull()
    }

    @Test
    fun oversizedPayloadsAreIgnoredUnread() {
        val padded = WatchLinkCodec.encodeRecording(recording.copy(trailName = "x".repeat(5_000)))

        assertThat(WatchLinkCodec.decodeRecording(padded)).isNull()
    }

    @Test
    fun aBlankTrailNameReadsAsNone() {
        val blank = WatchLinkCodec.encodeRecording(recording.copy(trailName = "  "))

        assertThat(WatchLinkCodec.decodeRecording(blank)?.trailName).isNull()
    }

    /**
     * A Stop the phone kept unsaved reads as kept on a watch that knows the refusal, and as the
     * hike having ended on the phone on a watch built before it, which knows neither the refusal
     * nor its flag: never as an answer it throws away and reports as a phone out of reach.
     */
    @Test
    fun aKeptStopReadsAsKeptOnThisWatchAndAsAnEndedHikeOnAWatchFromBeforeIt() {
        val kept = WatchCommandOutcome(
            commandId = "press-1",
            recording = recording.copy(state = WatchPhoneRecordingState.IDLE, recordingToken = null),
            refusal = WatchCommandRefusal.KEPT_UNSAVED
        )
        val payload = WatchLinkCodec.encodeOutcome(kept)

        assertThat(WatchLinkCodec.decodeOutcome(payload)).isEqualTo(kept)

        val asAnOlderWatchReadsIt = previousWatchJson.decodeFromString<PreviousOutcomeWire>(payload.decodeToString())
        assertThat(asAnOlderWatchReadsIt.schemaVersion).isEqualTo(WatchCommandOutcome.SCHEMA_VERSION)
        assertThat(asAnOlderWatchReadsIt.commandId).isEqualTo("press-1")
        assertThat(asAnOlderWatchReadsIt.refusal).isIn(PREVIOUS_REFUSAL_KEYS)
        assertThat(WatchCommandRefusal.fromWireKey(checkNotNull(asAnOlderWatchReadsIt.refusal)))
            .isEqualTo(WatchCommandRefusal.RECORDING_CHANGED)
    }

    /** An answer from a phone built before the kept refusal has no flag, and reads as it always did. */
    @Test
    fun anAnswerFromAPhoneBeforeTheKeptRefusalReadsAsItAlwaysDid() {
        PREVIOUS_REFUSAL_KEYS.forEach { key ->
            val fromAnOlderPhone = WatchLinkCodec.encodeOutcome(WatchCommandOutcome("a", recording))
                .decodeToString()
                .replace("\"refusal\":null", "\"refusal\":\"$key\"")
                .replace(",\"keptUnsaved\":false", "")
            assertThat(fromAnOlderPhone).doesNotContain("keptUnsaved")

            val decoded = WatchLinkCodec.decodeOutcome(fromAnOlderPhone.toByteArray())

            assertThat(decoded?.refusal).isEqualTo(WatchCommandRefusal.fromWireKey(key))
            assertThat(decoded?.refusal).isNotEqualTo(WatchCommandRefusal.KEPT_UNSAVED)
        }
    }

    /** The outcome as the watch decoded it before the kept refusal: these fields, all others ignored. */
    @Serializable
    private data class PreviousOutcomeWire(
        val schemaVersion: Int,
        val commandId: String,
        val refusal: String? = null,
        val recording: JsonObject
    )

    /** The settings as the watch decoded them before the unit: these fields, all others ignored. */
    @Serializable
    private data class PreviousSettingsWire(
        val schemaVersion: Int,
        val autoPauseEnabled: Boolean,
        val junctionWarningsEnabled: Boolean? = null
    )

    private companion object {
        /** Every refusal key a watch built before the kept refusal can read. */
        val PREVIOUS_REFUSAL_KEYS = listOf("noActiveRecording", "busyFinishing", "recordingChanged", "finishOnPhone")

        val previousWatchJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}
