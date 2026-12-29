package app.openhikes.wear.record

import app.openhikes.core.common.watch.WatchWalkCodec
import app.openhikes.core.model.WatchWalkRejection
import app.openhikes.core.model.WatchWalkRetryCount
import app.openhikes.core.model.WatchWalkTransfer
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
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
        val walk = WatchRecordingFixtures.walk(points = 5)
        val firstId = outbox.put(walk)
        val first = outbox.read(walk.id)

        val secondId = outbox.put(walk)
        val shorterId = outbox.put(walk.copy(points = walk.points.take(3)))

        assertThat(firstId).isEqualTo(walk.id)
        assertThat(secondId).isEqualTo(walk.id)
        assertThat(shorterId).isEqualTo(walk.id)
        assertThat(outbox.read(walk.id)).isEqualTo(first)
        assertThat(outbox.waiting()).hasSize(1)
    }

    @Test
    fun theAnswerForOneVersionRemovesThatVersionAloneWithWhatIsRememberedOfIt() {
        val full = WatchRecordingFixtures.walk(points = 5)
        val shorter = full.copy(endedAtEpochMillis = full.points[2].timestampEpochMillis, points = full.points.take(3))
        outbox.put(shorter)
        val shorterDigest = outbox.readForTransfer(shorter.id)!!.version
        outbox.put(full)

        assertThat(outbox.removeIfUnchanged(full.id, shorterDigest)).isFalse()
        assertThat(WatchWalkCodec.decode(outbox.read(full.id)!!)).isEqualTo(full)

        val fullDigest = outbox.readForTransfer(full.id)!!.version
        outbox.markRetryCount(full.id, WatchWalkRetryCount(fullDigest.digest, 1))
        assertThat(outbox.removeIfUnchanged(full.id, fullDigest)).isTrue()
        assertThat(outbox.waiting()).isEmpty()
        assertThat(outbox.retryCount(full.id)).isNull()
        assertThat(outbox.removeIfUnchanged(full.id, fullDigest)).isFalse()
    }

    @Test
    fun puttingACoveringWalkReplacesAnOlderShorterOneAndClearsItsSidecars() {
        val full = WatchRecordingFixtures.walk(points = 5)
        val shorter = full.copy(points = full.points.take(3), endedAtEpochMillis = full.points[2].timestampEpochMillis)
        outbox.put(shorter)
        outbox.markRejected(shorter.id, WatchWalkRejection("d".repeat(64), 1L, 1L))
        outbox.markRetryCount(shorter.id, WatchWalkRetryCount("d".repeat(64), 2))

        val storedId = outbox.put(full)

        assertThat(storedId).isEqualTo(full.id)
        assertThat(outbox.waiting().map { it.walkId }).containsExactly(full.id)
        assertThat(WatchWalkCodec.decode(outbox.read(full.id)!!)).isEqualTo(full)
        assertThat(outbox.rejection(full.id)).isNull()
        assertThat(outbox.retryCount(full.id)).isNull()
    }

    @Test
    fun puttingOverUnreadableBytesReplacesThem() {
        val walk = WatchRecordingFixtures.walk(id = "walk-1", points = 4)
        directory.mkdirs()
        File(directory, "${walk.startedAtEpochMillis - 1_000L}_walk-1.walk").writeBytes("corrupt".encodeToByteArray())

        val storedId = outbox.put(walk)

        assertThat(storedId).isEqualTo(walk.id)
        assertThat(outbox.waiting().map { it.walkId }).containsExactly(walk.id)
        assertThat(WatchWalkCodec.decode(outbox.read(walk.id)!!)).isEqualTo(walk)
    }

    @Test
    fun puttingOverAWrongIdEntryRescuesItUnderItsOwnId() {
        val misfiled = WatchRecordingFixtures.walk(id = "other-walk", points = 4)
        val incoming = WatchRecordingFixtures.walk(id = "walk-1", points = 5)
        directory.mkdirs()
        File(directory, "${incoming.startedAtEpochMillis}_walk-1.walk").writeBytes(WatchWalkCodec.encode(misfiled))

        val storedId = outbox.put(incoming)

        assertThat(storedId).isEqualTo("walk-1")
        assertThat(outbox.waiting().map { it.walkId }).containsExactly("other-walk", "walk-1")
        assertThat(WatchWalkCodec.decode(outbox.read("other-walk")!!)).isEqualTo(misfiled)
        assertThat(WatchWalkCodec.decode(outbox.read("walk-1")!!)).isEqualTo(incoming)
    }

    @Test
    fun puttingADivergentWalkProtectsBothVersionsAndStaysIdempotent() {
        val first = WatchRecordingFixtures.walk(id = "walk-1", points = 4)
        outbox.put(first)
        val firstBytes = outbox.read(first.id)
        val divergent = first.copy(trailName = "Renamed")

        val altId = outbox.put(divergent)
        val altBytes = outbox.read(altId)
        val retryId = outbox.put(divergent)

        assertThat(altId).isNotEqualTo(first.id)
        assertThat(retryId).isEqualTo(altId)
        assertThat(outbox.read(first.id)).isEqualTo(firstBytes)
        assertThat(outbox.read(altId)).isEqualTo(altBytes)
        assertThat(WatchWalkCodec.decode(altBytes!!)).isEqualTo(divergent.copy(id = altId))
        assertThat(outbox.waiting().map { it.walkId }).containsExactly(first.id, altId)
    }

    @Test
    fun aListingErrorThrowsInsteadOfLookingEmpty() {
        directory.writeText("not-a-directory")

        val thrown = runCatching { outbox.waiting() }.exceptionOrNull()
        assertThat(thrown).isInstanceOf(java.io.IOException::class.java)
    }

    @Test
    fun aStorageFailureDuringRepairLeavesTheExistingFileUntouched() {
        val walk = WatchRecordingFixtures.walk(id = "walk-1", points = 4)
        directory.mkdirs()
        val broken = "corrupt".encodeToByteArray()
        File(directory, "${walk.startedAtEpochMillis}_walk-1.walk").writeBytes(broken)
        // A directory at the temp-file path forces FileOutputStream to throw IOException on repair.
        File(directory, "${walk.id}.tmp").mkdirs()

        val thrown = runCatching { outbox.put(walk) }.exceptionOrNull()

        assertThat(thrown).isInstanceOf(java.io.IOException::class.java)
        assertThat(outbox.read(walk.id)).isEqualTo(broken)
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
    fun anOversizedWalkIsStreamedAndDiscardChecksEvenItsLastByte() {
        directory.mkdirs()
        val file = File(directory, "1_damaged.walk")
        val size = WatchWalkTransfer.MAX_WALK_BYTES + 1L
        RandomAccessFile(file, "rw").use { it.setLength(size) }
        val payload = checkNotNull(outbox.readForTransfer("damaged"))
        assertThat(payload.bytes).isNull()
        assertThat(payload.digest).isEqualTo(WatchWalkCodec.digest(ByteArray(size.toInt())))
        assertThat(file.length()).isEqualTo(size)

        RandomAccessFile(file, "rw").use {
            it.seek(size - 1L)
            it.write(1)
        }
        assertThat(outbox.removeIfUnchanged("damaged", payload.version)).isFalse()
        assertThat(file.length()).isEqualTo(size)

        val repaired = WatchRecordingFixtures.walk(id = "damaged")
        outbox.put(repaired)
        assertThat(outbox.removeIfUnchanged("damaged", payload.version)).isFalse()
        assertThat(WatchWalkCodec.decode(outbox.read("damaged")!!)).isEqualTo(repaired)
    }

    @Test
    fun aLocalRejectionSurvivesRestartWithoutImplicatingThePhone() {
        directory.mkdirs()
        File(directory, "1_damaged.walk").writeBytes(byteArrayOf())
        val rejection = WatchWalkRejection(WatchWalkCodec.digest(byteArrayOf()), phoneVersion = null, watchVersion = 3L)
        outbox.markRejected("damaged", rejection)

        val reopened = FileWatchWalkOutbox(directory)
        assertThat(reopened.rejection("damaged")).isEqualTo(rejection)
        assertThat(reopened.read("damaged")).isEqualTo(byteArrayOf())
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

        reopened.clearRejections { it == rejection }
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
