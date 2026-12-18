package app.openhikes.wear.record

import app.openhikes.core.common.watch.WatchWalkCodec
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileWatchWalkOutboxTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val directory by lazy { File(folder.root, "walks") }
    private val outbox by lazy { FileWatchWalkOutbox(directory) }

    @Test
    fun anEmptyOutboxHasNothingWaiting() {
        assertThat(outbox.waiting()).isEmpty()
        assertThat(outbox.read("walk-1")).isNull()
    }

    @Test
    fun walksWaitOldestFirstAndReadBackAsSaved() {
        val later = WatchRecordingFixtures.walk(
            id = "later",
            startedAt =
            WatchRecordingFixtures.START_MILLIS + 86_400_000L
        )
        val earlier = WatchRecordingFixtures.walk(id = "earlier")
        outbox.put(later)
        outbox.put(earlier)

        val reopened = FileWatchWalkOutbox(directory)

        assertThat(reopened.waiting().map { it.walkId }).containsExactly("earlier", "later").inOrder()
        assertThat(WatchWalkCodec.decode(reopened.read("later")!!)).isEqualTo(later)
    }

    @Test
    fun keepingAWalkTwiceKeepsItsFirstBytes() {
        val walk = WatchRecordingFixtures.walk()
        outbox.put(walk)
        val first = outbox.read(walk.id)

        outbox.put(walk.copy(trailName = "Renamed"))

        assertThat(outbox.read(walk.id)).isEqualTo(first)
        assertThat(outbox.waiting()).hasSize(1)
    }

    @Test
    fun removingAWalkLetsItGo() {
        outbox.put(WatchRecordingFixtures.walk(id = "a"))
        outbox.put(WatchRecordingFixtures.walk(id = "b"))

        outbox.remove("a")

        assertThat(outbox.waiting().map { it.walkId }).containsExactly("b")
    }

    @Test
    fun leftoversOfAnInterruptedWriteAreNotWalks() {
        directory.mkdirs()
        File(directory, "walk-1.tmp").writeText("half")
        File(directory, "notes.txt").writeText("x")
        File(directory, "nope_../x.walk".replace("/", "")).writeText("x")

        assertThat(outbox.waiting()).isEmpty()
    }
}
