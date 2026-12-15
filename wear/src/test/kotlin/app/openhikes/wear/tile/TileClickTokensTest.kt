package app.openhikes.wear.tile

import app.openhikes.core.model.WatchRecordingAction
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TileClickTokensTest {
    @Test
    fun aTapActsOnceOnTheRecordingItWasDrawnFor() {
        val tokens = TileClickTokens()
        val id = tokens.issue(WatchRecordingAction.PAUSE, recordingToken = "s-1")

        assertThat(tokens.consume(id)).isEqualTo(TileClickTokens.IssuedPress(WatchRecordingAction.PAUSE, "s-1"))
        assertThat(tokens.consume(id)).isNull()
    }

    @Test
    fun idsFromAnotherProcessOrAFixedNameNeverAct() {
        val tokens = TileClickTokens()
        tokens.issue(WatchRecordingAction.RESUME, recordingToken = "s-1")

        assertThat(tokens.consume("resume")).isNull()
        assertThat(tokens.consume("")).isNull()
    }

    @Test
    fun aPressButtonFromAnEarlierProcessIsToldApartFromOtherTaps() {
        val earlier = TileClickTokens().issue(WatchRecordingAction.PAUSE, recordingToken = "s-1")
        val tokens = TileClickTokens()

        assertThat(tokens.isUnmatchedPress(earlier)).isTrue()
        assertThat(tokens.isUnmatchedPress("open")).isFalse()
        assertThat(tokens.isUnmatchedPress("")).isFalse()
        val live = tokens.issue(WatchRecordingAction.PAUSE, recordingToken = "s-1")
        assertThat(tokens.isUnmatchedPress(live)).isFalse()
    }

    @Test
    fun everyDrawGetsAFreshIdAndOnlyRecentDrawsStayLive() {
        val tokens = TileClickTokens()
        val first = tokens.issue(WatchRecordingAction.PAUSE, recordingToken = null)
        val second = tokens.issue(WatchRecordingAction.PAUSE, recordingToken = null)
        repeat(8) { tokens.issue(WatchRecordingAction.RESUME, recordingToken = null) }

        assertThat(first).isNotEqualTo(second)
        assertThat(tokens.consume(first)).isNull()
        assertThat(tokens.consume(second)).isNull()
    }
}
