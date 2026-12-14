package app.openhikes.wear.tile

import app.openhikes.core.model.WatchRecordingAction
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TileClickTokensTest {
    @Test
    fun aTapActsOnceAndARepeatedIdDoesNothing() {
        val tokens = TileClickTokens()
        val id = tokens.issue(WatchRecordingAction.PAUSE)

        assertThat(tokens.consume(id)).isEqualTo(WatchRecordingAction.PAUSE)
        assertThat(tokens.consume(id)).isNull()
    }

    @Test
    fun idsFromAnotherProcessOrAFixedNameNeverAct() {
        val tokens = TileClickTokens()
        tokens.issue(WatchRecordingAction.RESUME)

        assertThat(tokens.consume("resume")).isNull()
        assertThat(tokens.consume("")).isNull()
    }

    @Test
    fun everyDrawGetsAFreshIdAndOnlyRecentDrawsStayLive() {
        val tokens = TileClickTokens()
        val first = tokens.issue(WatchRecordingAction.PAUSE)
        val second = tokens.issue(WatchRecordingAction.PAUSE)
        repeat(8) { tokens.issue(WatchRecordingAction.RESUME) }

        assertThat(first).isNotEqualTo(second)
        assertThat(tokens.consume(first)).isNull()
        assertThat(tokens.consume(second)).isNull()
    }
}
