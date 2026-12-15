package app.openhikes.core.common.watch

import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchCommandOutcome
import app.openhikes.core.model.WatchCommandRefusal
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.model.WatchRecordingAction
import app.openhikes.core.model.WatchRecordingCommand
import com.google.common.truth.Truth.assertThat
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
    fun aRecordingRequestIsRecognizedAndNothingElseIs() {
        assertThat(WatchLinkCodec.isRecordingRequest(WatchLinkCodec.encodeRecordingRequest())).isTrue()
        assertThat(WatchLinkCodec.isRecordingRequest("""{"schemaVersion":2}""".encodeToByteArray())).isFalse()
        assertThat(WatchLinkCodec.isRecordingRequest("nope".encodeToByteArray())).isFalse()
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
}
