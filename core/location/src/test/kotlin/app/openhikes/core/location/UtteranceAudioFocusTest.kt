package app.openhikes.core.location

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class UtteranceAudioFocusTest {
    private var nextRequest = 0
    private val held = mutableListOf<Int>()
    private val focus = UtteranceAudioFocus(
        acquire = { (++nextRequest).also { held += it } },
        release = { request -> held -= request }
    )

    @Test
    fun flushedUtteranceStoppingLateKeepsFocusForTheCueNowPlaying() {
        focus.acquireFor("cue-1")
        focus.acquireFor("cue-2")

        // QUEUE_FLUSH: the engine reports the cut-off cue after the new one took focus.
        focus.releaseFor("cue-1")

        assertThat(held).containsExactly(2)
    }

    @Test
    fun owningUtteranceFinishingReleasesFocus() {
        focus.acquireFor("cue-1")

        focus.releaseFor("cue-1")

        assertThat(held).isEmpty()
    }

    @Test
    fun newCueReleasesThePreviousRequestAndStopReleasesEverything() {
        focus.acquireFor("cue-1")
        focus.acquireFor("cue-2")
        assertThat(held).containsExactly(2)

        focus.releaseAll()
        focus.releaseFor("cue-2")

        assertThat(held).isEmpty()
    }

    @Test
    fun unknownUtteranceNeverReleasesFocus() {
        focus.acquireFor("cue-1")

        focus.releaseFor(null)
        focus.releaseFor("other")

        assertThat(held).containsExactly(1)
    }
}
