package app.openhikes.wear.record

import app.openhikes.core.common.watch.WatchWalkCodec
import app.openhikes.core.model.WatchWalkRejection
import app.openhikes.core.model.WatchWalkRetryCount
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import org.junit.Assert.assertThrows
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

    @Test
    fun aRejectionIsRememberedAcrossRestartsAndGoesWithItsWalk() {
        outbox.put(WatchRecordingFixtures.walk(id = "a"))
        val rejection = WatchWalkRejection(digest = "d".repeat(64), phoneVersion = 7L, watchVersion = 3L)

        outbox.markRejected("a", rejection)
        outbox.markRejected("not-here", rejection)

        val reopened = FileWatchWalkOutbox(directory)
        assertThat(reopened.rejection("a")).isEqualTo(rejection)
        assertThat(reopened.rejection("not-here")).isNull()
        assertThat(reopened.waiting().map { it.walkId }).containsExactly("a")

        reopened.clearRejection("a")
        assertThat(reopened.rejection("a")).isNull()

        reopened.markRejected("a", rejection)
        reopened.remove("a")
        assertThat(directory.list().orEmpty().toList()).isEmpty()
    }

    @Test
    fun aWalksCountOfAttemptsIsRememberedAcrossRestartsAndGoesWithItsWalk() {
        outbox.put(WatchRecordingFixtures.walk(id = "a"))
        val count = WatchWalkRetryCount("d".repeat(64), 3)

        outbox.markRetryCount("a", count)
        outbox.markRetryCount("absent", count)

        val reopened = FileWatchWalkOutbox(directory)
        assertThat(reopened.retryCount("a")).isEqualTo(count)
        assertThat(reopened.retryCount("absent")).isNull()
        assertThat(reopened.waiting().map { it.walkId }).containsExactly("a")

        reopened.remove("a")
        assertThat(reopened.retryCount("a")).isNull()
        assertThat(directory.listFiles().orEmpty()).isEmpty()
    }

    @Test
    fun aFailedRemovalThrowsAndKeepsTheWalkAndItsSidecars() {
        outbox.put(WatchRecordingFixtures.walk(id = "a"))
        val rejection = WatchWalkRejection(digest = "d".repeat(64), phoneVersion = 7L, watchVersion = 3L)
        val count = WatchWalkRetryCount("d".repeat(64), 2)
        outbox.markRejected("a", rejection)
        outbox.markRetryCount("a", count)

        val failing = FileWatchWalkOutbox(directory) { file ->
            !file.name.endsWith(".walk") && file.delete()
        }

        assertThrows(IOException::class.java) { failing.remove("a") }

        val reopened = FileWatchWalkOutbox(directory)
        assertThat(reopened.waiting().map { it.walkId }).containsExactly("a")
        assertThat(reopened.rejection("a")).isEqualTo(rejection)
        assertThat(reopened.retryCount("a")).isEqualTo(count)

        reopened.remove("a")
        assertThat(reopened.waiting()).isEmpty()
        assertThat(directory.listFiles().orEmpty()).isEmpty()
    }
}
