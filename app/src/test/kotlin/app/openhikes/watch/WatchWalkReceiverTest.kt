package app.openhikes.watch

import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WatchWalkCodec
import app.openhikes.core.common.watch.WatchWalkTransferCodec
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.RecordingPreparation
import app.openhikes.core.model.RecordingPreparationResult
import app.openhikes.core.model.WatchWalk
import app.openhikes.core.model.WatchWalkAnswer
import app.openhikes.core.model.WatchWalkChunk
import app.openhikes.core.model.WatchWalkOffer
import app.openhikes.core.model.WatchWalkTransfer
import app.openhikes.core.testing.EnglishHikeTitleWords
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.android.FakeHikeRepository
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.util.Random
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class WatchWalkReceiverTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val link = FakeWearableMessageLink().apply {
        setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, listOf(WATCH))
    }
    private val hikes = FakeHikeRepository()
    private val startMillis = 1_767_225_600_000L

    /** Twenty fixes, a pause the hiker walked a kilometer through, and twenty more. */
    private val walk = WatchWalk(
        id = "2b1f0c4e-9a7d-4c3b-8e21-5f6a7b8c9d0e",
        startedAtEpochMillis = startMillis,
        endedAtEpochMillis = startMillis + 1_000_000L,
        trailName = null,
        points = (0 until 20).map { point(it * 5L, it * 10.0) } +
            (0 until 20).map {
                point(
                    600L + it * 5L,
                    1_200.0 + it * 10.0,
                    if (it ==
                        0
                    ) {
                        RecordingPointFlags.RESUMED
                    } else {
                        0
                    }
                )
            }
    )

    private fun point(seconds: Long, metersNorth: Double, flags: Int = RecordingPointFlags.NONE) = RecordingPoint(
        latitude = 47.0 + metersNorth / METERS_PER_DEGREE,
        longitude = 19.0,
        timestampEpochMillis = startMillis + seconds * 1000L,
        horizontalAccuracyMeters = 5.0,
        elevationMeters = 500.0,
        flags = flags
    )

    private fun TestScope.receiver(
        libraryStorage: LibraryStorage = LibraryStorage.Durable,
        repository: HikeRepository = hikes
    ) = WatchWalkReceiver(
        link = link,
        hikeRepository = repository,
        libraryStorage = libraryStorage,
        inbox = WatchWalkInbox(folder.root) { startMillis },
        titleWords = EnglishHikeTitleWords,
        appVersion = PHONE_VERSION,
        ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        applicationScope = backgroundScope
    )

    private class Transfer(val offer: WatchWalkOffer, val bytes: ByteArray) {
        fun chunk(index: Int, damaged: Boolean = false): WatchWalkChunk {
            val start = index * WatchWalkTransfer.CHUNK_BYTES
            val part = bytes.copyOfRange(start, start + WatchWalkTransfer.chunkSize(bytes.size, index))
            if (damaged) part[0] = (part[0] + 1).toByte()
            return WatchWalkChunk(offer.walkId, offer.digest, offer.byteCount, index, part)
        }
    }

    private fun transferOf(walk: WatchWalk): Transfer {
        val bytes = WatchWalkCodec.encode(walk)
        val offer =
            WatchWalkOffer(walk.id, WatchWalkCodec.digest(bytes), bytes.size, WatchWalkTransfer.chunkCount(bytes.size))
        return Transfer(offer, bytes)
    }

    private suspend fun WatchWalkReceiver.offer(transfer: Transfer, from: String = WATCH): WatchWalkAnswer? =
        handled(WearableMessage(from, WatchLinkPaths.WALK_OFFER, WatchWalkTransferCodec.encodeOffer(transfer.offer)))

    private suspend fun WatchWalkReceiver.send(chunk: WatchWalkChunk): WatchWalkAnswer? =
        handled(WearableMessage(WATCH, WatchLinkPaths.WALK_CHUNK, WatchWalkTransferCodec.encodeChunk(chunk)))

    /** Handles [message] and answers what the phone said back, if it said anything. */
    private suspend fun WatchWalkReceiver.handled(message: WearableMessage): WatchWalkAnswer? {
        val before = link.sentTo(WatchLinkPaths.WALK_ANSWER).size
        handle(message)
        val answers = link.sentTo(WatchLinkPaths.WALK_ANSWER)
        return answers.drop(before).lastOrNull()?.let { WatchWalkTransferCodec.decodeAnswer(it.payload) }
    }

    /** Sends the whole walk the way the watch does: an offer, then each chunk the phone asks for. */
    private suspend fun WatchWalkReceiver.sendWhole(transfer: Transfer): WatchWalkAnswer? {
        var answer = offer(transfer)
        while (answer is WatchWalkAnswer.Next) answer = send(transfer.chunk(answer.index))
        return answer
    }

    /** How many hikes in the library came from versions of [walk]. */
    private suspend fun storedHikeCount(of: WatchWalk = walk): Int =
        hikes.hikes.first().count { it.id.value.startsWith("${of.id}-") }

    private suspend fun hikeOf(transfer: Transfer) =
        hikes.observeHike(WatchWalkReceiver.hikeIdOf(transfer.offer)).first()

    @Test
    fun aWalkFromTheWatchArrivesAsAnOrdinaryHikeWithItsPauseBreak() = runTest {
        val zeroHeights = walk.copy(points = walk.points.map { it.copy(elevationMeters = 0.0) })
        val transfer = transferOf(zeroHeights)

        val answer = receiver().sendWhole(transfer)

        assertThat(answer).isEqualTo(WatchWalkAnswer.Stored(walk.id, transfer.offer.digest))
        val hike = hikeOf(transfer)!!
        assertThat(hike.title).startsWith("Watch Hike, ")
        assertThat(hike.dateEpochMillis).isEqualTo(startMillis)
        assertThat(hike.route.count { it.isPauseBoundary }).isEqualTo(1)
        assertThat(hike.distanceMeters).isWithin(5.0).of(380.0)
        assertThat(hike.route.map { it.elevationMeters }).isEqualTo(List(walk.points.size) { null })
    }

    @Test
    fun aWalkAlongATrailIsNamedAfterIt() = runTest {
        val transfer = transferOf(walk.copy(trailName = "Ridge Loop"))
        receiver().sendWhole(transfer)

        assertThat(hikeOf(transfer)!!.title).isEqualTo("Ridge Loop")
    }

    @Test
    fun aLongWalkCrossesInChunksAskedForOneAtATime() = runTest {
        val long = longWalk()
        val transfer = transferOf(long)
        assertThat(transfer.offer.chunkCount).isAtLeast(2)
        val receiver = receiver()

        assertThat(receiver.offer(transfer)).isEqualTo(WatchWalkAnswer.Next(long.id, transfer.offer.digest, 0))
        assertThat(receiver.send(transfer.chunk(0))).isEqualTo(WatchWalkAnswer.Next(long.id, transfer.offer.digest, 1))
        assertThat(hikeOf(transfer)).isNull()

        assertThat(receiver.sendWhole(transfer)).isEqualTo(WatchWalkAnswer.Stored(long.id, transfer.offer.digest))
        assertThat(hikeOf(transfer)).isNotNull()
    }

    @Test
    fun anInterruptedTransferResumesWhereItStoppedAfterTheAppRestarts() = runTest {
        val long = longWalk()
        val transfer = transferOf(long)
        receiver().apply {
            offer(transfer)
            send(transfer.chunk(0))
        }

        val restarted = receiver()

        assertThat(restarted.offer(transfer)).isEqualTo(WatchWalkAnswer.Next(long.id, transfer.offer.digest, 1))
    }

    @Test
    fun aChunkSentTwiceOrAheadOfItsTurnAsksForTheOneMissing() = runTest {
        val long = longWalk()
        val transfer = transferOf(long)
        assertThat(transfer.offer.chunkCount).isAtLeast(3)
        val receiver = receiver()
        receiver.offer(transfer)
        receiver.send(transfer.chunk(0))

        assertThat(receiver.send(transfer.chunk(0))).isEqualTo(WatchWalkAnswer.Next(long.id, transfer.offer.digest, 1))
        assertThat(receiver.send(transfer.chunk(2))).isEqualTo(WatchWalkAnswer.Next(long.id, transfer.offer.digest, 1))
    }

    @Test
    fun aWalkSentAgainAfterItsAnswerWasLostIsStillOneHike() = runTest {
        val transfer = transferOf(walk)
        val receiver = receiver()
        receiver.sendWhole(transfer)

        val again = receiver.sendWhole(transfer)
        val lastChunkAgain = receiver.send(transfer.chunk(transfer.offer.chunkCount - 1))

        assertThat(again).isEqualTo(WatchWalkAnswer.Stored(walk.id, transfer.offer.digest))
        assertThat(lastChunkAgain).isEqualTo(WatchWalkAnswer.Stored(walk.id, transfer.offer.digest))
        assertThat(hikes.watchWalkSaveCount).isEqualTo(1)
        assertThat(storedHikeCount()).isEqualTo(1)
    }

    @Test
    fun twoSendsOfOneWalkRacingEachOtherEndAsOneHike() = runTest {
        val transfer = transferOf(walk)
        val receiver = receiver()

        val answers = (0 until 4).map { async { receiver.sendWhole(transfer) } }.awaitAll()

        assertThat(answers.toSet()).containsExactly(WatchWalkAnswer.Stored(walk.id, transfer.offer.digest))
        assertThat(hikes.watchWalkSaveCount).isEqualTo(1)
    }

    @Test
    fun aDeliveryTheLinkRepeatsWhileTheWalkIsAlreadyHereIsStoredOnce() = runTest {
        val transfer = transferOf(walk)
        val receiver = receiver()
        receiver.offer(transfer)
        val chunk =
            WearableMessage(WATCH, WatchLinkPaths.WALK_CHUNK, WatchWalkTransferCodec.encodeChunk(transfer.chunk(0)))

        receiver.receive(chunk)
        receiver.receive(chunk)
        runCurrent()

        assertThat(hikes.watchWalkSaveCount).isEqualTo(1)
        assertThat(
            link.sentTo(WatchLinkPaths.WALK_ANSWER).mapNotNull {
                WatchWalkTransferCodec.decodeAnswer(it.payload)
            }.takeLast(2)
        ).containsExactly(
            WatchWalkAnswer.Stored(walk.id, transfer.offer.digest),
            WatchWalkAnswer.Stored(walk.id, transfer.offer.digest)
        )
    }

    @Test
    fun aHikeTheHikerDeletedIsNotBroughtBackByAResend() = runTest {
        val transfer = transferOf(walk)
        val receiver = receiver()
        receiver.sendWhole(transfer)
        hikes.deleteHike(WatchWalkReceiver.hikeIdOf(transfer.offer))

        val again = receiver().sendWhole(transfer)

        assertThat(again).isEqualTo(WatchWalkAnswer.Stored(walk.id, transfer.offer.digest))
        assertThat(storedHikeCount()).isEqualTo(0)
    }

    @Test
    fun aWalkAlreadyInTheLibraryIsAnsweredStoredWithoutASecondHike() = runTest {
        val transfer = transferOf(walk)
        receiver().sendWhole(transfer)
        // The phone stored it, then lost its note of having done so.
        folder.root.resolve("stored").deleteRecursively()

        val again = receiver().sendWhole(transfer)

        assertThat(again).isEqualTo(WatchWalkAnswer.Stored(walk.id, transfer.offer.digest))
        assertThat(hikes.watchWalkSaveCount).isEqualTo(1)
    }

    @Test
    fun aWalkDamagedOnTheWayStartsOverAndIsNeverAHike() = runTest {
        val transfer = transferOf(walk)
        val receiver = receiver()
        receiver.offer(transfer)

        val answer = receiver.send(transfer.chunk(0, damaged = true))

        assertThat(answer).isEqualTo(WatchWalkAnswer.Next(walk.id, transfer.offer.digest, 0))
        assertThat(storedHikeCount()).isEqualTo(0)
        assertThat(receiver.sendWhole(transfer)).isEqualTo(WatchWalkAnswer.Stored(walk.id, transfer.offer.digest))
    }

    @Test
    fun aWalkTooShortToBeAHikeIsRejectedAndNothingIsStored() = runTest {
        val short = walk.copy(points = walk.points.take(1))
        val transfer = transferOf(short)

        val answer = receiver().sendWhole(transfer)

        assertThat(answer).isEqualTo(WatchWalkAnswer.Rejected(short.id, transfer.offer.digest, PHONE_VERSION))
        assertThat(storedHikeCount()).isEqualTo(0)
    }

    @Test
    fun aLibraryThatCouldNotBeOpenedTakesNothingAndAcknowledgesNothing() = runTest {
        val transfer = transferOf(walk)
        val receiver = receiver(libraryStorage = { LibraryStorageState.TEMPORARY })

        val offerAnswer = receiver.offer(transfer)
        val chunkAnswer = receiver.send(transfer.chunk(0))

        assertThat(offerAnswer).isEqualTo(WatchWalkAnswer.Unavailable(walk.id, transfer.offer.digest))
        assertThat(chunkAnswer).isEqualTo(WatchWalkAnswer.Unavailable(walk.id, transfer.offer.digest))
        assertThat(storedHikeCount()).isEqualTo(0)
        assertThat(folder.root.resolve("staging").listFiles().orEmpty()).isEmpty()
        assertThat(folder.root.resolve("stored").exists()).isFalse()
    }

    @Test
    fun aSaveThatFailsIsNotAcknowledgedAndTheNextSendStoresIt() = runTest {
        val transfer = transferOf(walk)
        val receiver = receiver()
        hikes.nextWatchWalkSaveFailure = IOException("disk full")

        assertThat(receiver.sendWhole(transfer)).isEqualTo(WatchWalkAnswer.Unavailable(walk.id, transfer.offer.digest))
        assertThat(receiver.sendWhole(transfer)).isEqualTo(WatchWalkAnswer.Stored(walk.id, transfer.offer.digest))
        assertThat(hikes.watchWalkSaveCount).isEqualTo(1)
    }

    @Test
    fun aWatchThatIsNotNearbyIsNotAnswered() = runTest {
        val transfer = transferOf(walk)

        val answer = receiver().offer(transfer, from = "elsewhere")

        assertThat(answer).isNull()
        assertThat(link.sentTo(WatchLinkPaths.WALK_ANSWER)).isEmpty()
    }

    @Test
    fun startingAsksNearbyWatchesForTheirWalks() = runTest {
        receiver().start()
        runCurrent()

        val requests = link.sentTo(WatchLinkPaths.WALK_REQUEST)
        assertThat(requests.map { it.nodeId }).containsExactly(WATCH)
        assertThat(WatchWalkTransferCodec.decodeWalkRequest(requests.single().payload)).isEqualTo(PHONE_VERSION)
    }

    @Test
    fun aLaunchThatCannotStoreWalksDoesNotAskForThem() = runTest {
        receiver(libraryStorage = { LibraryStorageState.TEMPORARY }).start()
        runCurrent()

        assertThat(link.sentTo(WatchLinkPaths.WALK_REQUEST)).isEmpty()
    }

    @Test
    fun onlyADurableLaunchExpiresAbandonedChunksEvenWithoutAWatch() = runTest {
        val long = longWalk()
        val abandoned = transferOf(long)
        val recent = transferOf(long.copy(id = "recent"))
        val staging = folder.root.resolve("staging")
        receiver().send(abandoned.chunk(0))
        val oldFile = staging.listFiles()!!.single()
        receiver().send(recent.chunk(0))
        // Set the ages after the last delivery, which also prunes abandoned files.
        assertThat(oldFile.setLastModified(startMillis - TimeUnit.DAYS.toMillis(31))).isTrue()
        val recentFile = staging.listFiles()!!.single { it != oldFile }
        assertThat(recentFile.setLastModified(startMillis - TimeUnit.DAYS.toMillis(29))).isTrue()
        link.setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, emptyList())

        receiver(libraryStorage = { LibraryStorageState.TEMPORARY }).start()
        runCurrent()
        assertThat(staging.listFiles()!!.toList()).containsExactly(oldFile, recentFile)

        receiver().start()
        runCurrent()
        assertThat(staging.listFiles()!!.toList()).containsExactly(recentFile)
        assertThat(recentFile.readBytes()).isEqualTo(recent.chunk(0).bytes)
    }

    @Test
    fun aLaunchAndARepeatEachClearBytesLeftBehindAfterTheNote() = runTest {
        val transfer = transferOf(walk)
        val inbox = WatchWalkInbox(folder.root) { startMillis }
        val stored = WatchWalkAnswer.Stored(walk.id, transfer.offer.digest)
        assertThat(receiver().sendWhole(transfer)).isEqualTo(stored)
        assertThat(inbox.append(transfer.chunk(0))).isTrue()

        receiver().start()
        runCurrent()
        assertThat(folder.root.resolve("staging").listFiles()!!).isEmpty()
        assertThat(inbox.hasStored(walk.id, transfer.offer.digest)).isTrue()

        assertThat(inbox.append(transfer.chunk(0))).isTrue()
        assertThat(receiver().offer(transfer)).isEqualTo(stored)
        assertThat(folder.root.resolve("staging").listFiles()!!).isEmpty()
        assertThat(hikes.watchWalkSaveCount).isEqualTo(1)
    }

    @Test
    fun aLongerVersionOfAStoredWalkIsAHikeOfItsOwnAndOnlyItsOwnVersionIsAnsweredStored() = runTest {
        val short = transferOf(walk.copy(points = walk.points.take(20), endedAtEpochMillis = startMillis + 200_000L))
        val long = transferOf(walk)
        val receiver = receiver()

        assertThat(receiver.sendWhole(short)).isEqualTo(WatchWalkAnswer.Stored(walk.id, short.offer.digest))
        // The watch carried the walk on after the first version crossed: the same id, other bytes.
        assertThat(receiver.offer(long)).isEqualTo(WatchWalkAnswer.Next(walk.id, long.offer.digest, 0))
        assertThat(receiver.sendWhole(long)).isEqualTo(WatchWalkAnswer.Stored(walk.id, long.offer.digest))

        assertThat(storedHikeCount()).isEqualTo(2)
        assertThat(hikeOf(short)!!.route.size).isLessThan(hikeOf(long)!!.route.size)
        assertThat(receiver.sendWhole(short)).isEqualTo(WatchWalkAnswer.Stored(walk.id, short.offer.digest))
        assertThat(receiver.sendWhole(long)).isEqualTo(WatchWalkAnswer.Stored(walk.id, long.offer.digest))
        assertThat(hikes.watchWalkSaveCount).isEqualTo(2)
    }

    @Test
    fun aShorterVersionArrivingAfterTheLongerOneIsKeptTooAndNothingIsLost() = runTest {
        val short = transferOf(walk.copy(points = walk.points.take(20), endedAtEpochMillis = startMillis + 200_000L))
        val long = transferOf(walk)
        val receiver = receiver()

        assertThat(receiver.sendWhole(long)).isEqualTo(WatchWalkAnswer.Stored(walk.id, long.offer.digest))
        assertThat(receiver.sendWhole(short)).isEqualTo(WatchWalkAnswer.Stored(walk.id, short.offer.digest))

        assertThat(storedHikeCount()).isEqualTo(2)
        assertThat(hikeOf(short)!!.route.size).isLessThan(hikeOf(long)!!.route.size)
    }

    @Test
    fun aWalkWithAPointThePhoneCannotReadIsStoredWithoutThatPoint() = runTest {
        val unreadable = walk.copy(
            points = walk.points.mapIndexed { index, point ->
                if (index ==
                    5
                ) {
                    point.copy(courseDegrees = 360.0)
                } else {
                    point
                }
            }
        )
        val transfer = transferOf(unreadable)
        val clean = transferOf(walk)
        val receiver = receiver()

        assertThat(receiver.sendWhole(transfer)).isEqualTo(WatchWalkAnswer.Stored(walk.id, transfer.offer.digest))
        receiver.sendWhole(clean)
        assertThat(hikeOf(transfer)!!.route.size).isEqualTo(hikeOf(clean)!!.route.size - 1)
    }

    @Test
    fun aProcessThatDiesBeforeTheHikeIsWrittenLeavesTheWalkToBeStoredWhenItIsNextSent() = runTest {
        val transfer = transferOf(walk)
        // The intent was written; the process died before the transaction.
        WatchWalkInbox(folder.root) { startMillis }
            .beginStoring(walk.id, transfer.offer.digest, WatchWalkReceiver.hikeIdOf(transfer.offer).value)

        val restarted = receiver()
        restarted.start()
        runCurrent()

        assertThat(restarted.sendWhole(transfer)).isEqualTo(WatchWalkAnswer.Stored(walk.id, transfer.offer.digest))
        assertThat(storedHikeCount()).isEqualTo(1)
        assertThat(WatchWalkInbox(folder.root) { startMillis }.pendingStores()).isEmpty()
    }

    @Test
    fun aProcessThatDiesAfterTheHikeIsWrittenStillRemembersItAndADeletedHikeStaysDeleted() = runTest {
        val transfer = transferOf(walk)
        val crashing = CrashingAfterSave(hikes)
        // The hike was written; the process died before the note.
        runCatching { receiver(repository = crashing).sendWhole(transfer) }
        assertThat(storedHikeCount()).isEqualTo(1)
        assertThat(WatchWalkInbox(folder.root) { startMillis }.hasStored(walk.id, transfer.offer.digest)).isFalse()

        val restarted = receiver()
        restarted.start()
        runCurrent()
        assertThat(folder.root.resolve("staging").listFiles()!!).isEmpty()
        hikes.deleteHike(WatchWalkReceiver.hikeIdOf(transfer.offer))

        assertThat(restarted.sendWhole(transfer)).isEqualTo(WatchWalkAnswer.Stored(walk.id, transfer.offer.digest))
        assertThat(storedHikeCount()).isEqualTo(0)
        assertThat(hikes.watchWalkSaveCount).isEqualTo(1)
    }

    @Test
    fun aRepeatThatFindsTheHikeBeforeTheLaunchSettledItIsStillOneHike() = runTest {
        val transfer = transferOf(walk)
        runCatching { receiver(repository = CrashingAfterSave(hikes)).sendWhole(transfer) }

        assertThat(receiver().sendWhole(transfer)).isEqualTo(WatchWalkAnswer.Stored(walk.id, transfer.offer.digest))
        assertThat(hikes.watchWalkSaveCount).isEqualTo(1)
        assertThat(folder.root.resolve("staging").listFiles()!!).isEmpty()
        assertThat(WatchWalkInbox(folder.root) { startMillis }.hasStored(walk.id, transfer.offer.digest)).isTrue()
    }

    @Test
    fun aLaunchDropsCommittedBytesEvenWhenTheirNoteStillCannotBeWritten() = runTest {
        val saved = transferOf(walk)
        val incomplete = transferOf(longWalk().copy(id = "nearby"))
        val inbox = WatchWalkInbox(folder.root) { startMillis }
        val blocked = folder.root.resolve("stored")
        blocked.writeText("in the way")
        runCatching { receiver(repository = CrashingAfterSave(hikes)).sendWhole(saved) }
        assertThat(storedHikeCount()).isEqualTo(1)
        assertThat(inbox.read(saved.offer)).isNotNull()
        assertThat(inbox.append(incomplete.chunk(0))).isTrue()

        receiver().start()
        runCurrent()
        assertThat(inbox.read(saved.offer)).isNull()
        val remaining = folder.root.resolve("staging").listFiles()!!.single()
        assertThat(remaining.readBytes()).isEqualTo(incomplete.chunk(0).bytes)
        assertThat(inbox.pendingStores().single().digest).isEqualTo(saved.offer.digest)
        assertThat(inbox.hasStored(walk.id, saved.offer.digest)).isFalse()

        assertThat(blocked.delete()).isTrue()
        receiver().start()
        runCurrent()
        assertThat(inbox.pendingStores()).isEmpty()
        assertThat(inbox.hasStored(walk.id, saved.offer.digest)).isTrue()
        assertThat(hikes.watchWalkSaveCount).isEqualTo(1)
    }

    @Test
    fun aNoteThatCannotBeWrittenIsNeverAnsweredStored() = runTest {
        val transfer = transferOf(walk)
        // Something in the way of the ledger: a file where its directory goes.
        folder.root.resolve("stored").writeText("in the way")

        assertThat(
            receiver().sendWhole(transfer)
        ).isEqualTo(WatchWalkAnswer.Unavailable(walk.id, transfer.offer.digest))
        assertThat(storedHikeCount()).isEqualTo(1)
        assertThat(folder.root.resolve("staging").listFiles()!!).isEmpty()

        folder.root.resolve("stored").delete()
        assertThat(receiver().sendWhole(transfer)).isEqualTo(WatchWalkAnswer.Stored(walk.id, transfer.offer.digest))
        assertThat(hikes.watchWalkSaveCount).isEqualTo(1)
    }

    private suspend fun WatchWalkReceiver.importAndDeleteBeforeNote(transfer: Transfer) {
        val blocked = folder.root.resolve("stored")
        blocked.writeText("in the way")
        assertThat(sendWhole(transfer)).isEqualTo(WatchWalkAnswer.Unavailable(walk.id, transfer.offer.digest))
        assertThat(storedHikeCount()).isEqualTo(1)
        hikes.deleteHike(WatchWalkReceiver.hikeIdOf(transfer.offer)).getOrThrow()
        assertThat(storedHikeCount()).isEqualTo(0)
        assertThat(blocked.delete()).isTrue()
    }

    @Test
    fun aRetryAfterDeletionRepairsTheFailedNoteWithoutRestoringTheHike() = runTest {
        val transfer = transferOf(walk)
        val phone = receiver()
        phone.importAndDeleteBeforeNote(transfer)

        assertThat(phone.offer(transfer)).isEqualTo(WatchWalkAnswer.Stored(walk.id, transfer.offer.digest))
        assertThat(storedHikeCount()).isEqualTo(0)
        assertThat(hikes.watchWalkSaveCount).isEqualTo(1)
    }

    @Test
    fun restartingAfterDeletionRepairsTheFailedNoteBeforeTheWatchRetries() = runTest {
        val transfer = transferOf(walk)
        receiver().importAndDeleteBeforeNote(transfer)
        val restarted = receiver()
        restarted.start()
        runCurrent()

        val inbox = WatchWalkInbox(folder.root) { startMillis }
        assertThat(inbox.hasStored(walk.id, transfer.offer.digest)).isTrue()
        assertThat(inbox.pendingStores()).isEmpty()
        assertThat(restarted.offer(transfer)).isEqualTo(WatchWalkAnswer.Stored(walk.id, transfer.offer.digest))
        assertThat(storedHikeCount()).isEqualTo(0)
        assertThat(hikes.watchWalkSaveCount).isEqualTo(1)
    }

    /** The hike and the short receipt the v12 migration would have preserved. */
    private suspend fun seedLegacyImport(transfer: Transfer): HikeId {
        val legacy = HikeId("${walk.id}-${transfer.offer.digest.take(16)}")
        val prepared = RecordingPreparation.prepare(walk.points, startMillis) as RecordingPreparationResult.Success
        hikes.saveWatchWalk(legacy, "Watch Hike", startMillis, walk.endedAtEpochMillis, prepared.prepared).getOrThrow()
        return legacy
    }

    @Test
    fun aLegacyHikeDeletedAfterUpgradeWhileTheNoteIsBlockedStaysDeleted() = runTest {
        val transfer = transferOf(walk)
        val legacy = seedLegacyImport(transfer)
        val inbox = WatchWalkInbox(folder.root) { startMillis }
        assertThat(inbox.beginStoring(walk.id, transfer.offer.digest, legacy.value)).isTrue()
        val blocked = folder.root.resolve("stored")
        blocked.writeText("in the way")
        val phone = receiver()
        phone.start()
        runCurrent()
        assertThat(inbox.pendingStores()).hasSize(1)
        assertThat(phone.offer(transfer)).isEqualTo(WatchWalkAnswer.Unavailable(walk.id, transfer.offer.digest))

        hikes.deleteHike(legacy).getOrThrow()
        assertThat(blocked.delete()).isTrue()
        val otherDigest = transfer.offer.digest.take(16) + "0".repeat(48)
        val other = Transfer(transfer.offer.copy(digest = otherDigest), transfer.bytes)
        assertThat(phone.offer(other)).isEqualTo(WatchWalkAnswer.Next(walk.id, otherDigest, 0))
        assertThat(phone.offer(transfer)).isEqualTo(WatchWalkAnswer.Stored(walk.id, transfer.offer.digest))
        // A restart after the note was repaired no longer has the intent to tell the two apart.
        assertThat(inbox.pendingStores()).isEmpty()
        assertThat(inbox.hasStored(walk.id, transfer.offer.digest)).isTrue()
        assertThat(receiver().offer(other)).isEqualTo(WatchWalkAnswer.Next(walk.id, otherDigest, 0))
        assertThat(inbox.hasStored(walk.id, otherDigest)).isFalse()
        assertThat(storedHikeCount()).isEqualTo(0)
        assertThat(hikes.watchWalkSaveCount).isEqualTo(1)
    }

    @Test
    fun aLegacyImportWithoutAnIntentOrNoteStillAnswersItsOffer() = runTest {
        val transfer = transferOf(walk)
        seedLegacyImport(transfer)
        assertThat(receiver().offer(transfer)).isEqualTo(WatchWalkAnswer.Stored(walk.id, transfer.offer.digest))
        assertThat(hikes.watchWalkSaveCount).isEqualTo(1)
    }

    @Test
    fun aNewReceiptNeverAcknowledgesAnotherDigestWithTheSamePrefixAfterDeletion() = runTest {
        val transfer = transferOf(walk)
        val phone = receiver()
        phone.importAndDeleteBeforeNote(transfer)
        val digest = transfer.offer.digest
        val otherDigest = digest.take(16) + "0".repeat(48)
        val other = Transfer(transfer.offer.copy(digest = otherDigest), transfer.bytes)

        assertThat(phone.offer(other)).isEqualTo(WatchWalkAnswer.Next(walk.id, otherDigest, 0))
        assertThat(phone.offer(transfer)).isEqualTo(WatchWalkAnswer.Stored(walk.id, digest))
        assertThat(storedHikeCount()).isEqualTo(0)
    }

    @Test
    fun longIdsKeepTheEntireVersionInABoundedHikeId() {
        val offer = transferOf(walk).offer.copy(walkId = "a".repeat(WatchWalk.MAX_ID_LENGTH), digest = "0".repeat(64))
        val id = WatchWalkReceiver.hikeIdOf(offer)
        assertThat(id.value.length).isAtMost(100)
        assertThat(WatchWalkReceiver.hikeIdOf(offer.copy(digest = "0".repeat(63) + "1"))).isNotEqualTo(id)
        assertThat(WatchWalkReceiver.hikeIdOf(offer.copy(walkId = offer.walkId.dropLast(1) + "b"))).isNotEqualTo(id)
    }

    @Test
    fun anIntentThatCannotBeWrittenStoresNothing() = runTest {
        val transfer = transferOf(walk)
        folder.root.resolve("storing").writeText("in the way")

        assertThat(
            receiver().sendWhole(transfer)
        ).isEqualTo(WatchWalkAnswer.Unavailable(walk.id, transfer.offer.digest))
        assertThat(storedHikeCount()).isEqualTo(0)
    }

    @Test
    fun aLaunchThatCannotStoreLeavesBegunSavesAlone() = runTest {
        val transfer = transferOf(walk)
        val inbox = WatchWalkInbox(folder.root) { startMillis }
        inbox.beginStoring(walk.id, transfer.offer.digest, WatchWalkReceiver.hikeIdOf(transfer.offer).value)

        receiver(libraryStorage = { LibraryStorageState.TEMPORARY }).start()
        runCurrent()

        assertThat(inbox.pendingStores()).hasSize(1)
    }

    /** A process that dies just after the hike's transaction commits. */
    private class CrashingAfterSave(private val inner: FakeHikeRepository) : HikeRepository by inner {
        override suspend fun saveWatchWalk(
            hikeId: HikeId,
            title: String,
            startedAtEpochMillis: Long,
            endedAtEpochMillis: Long,
            prepared: PreparedRecording
        ): Result<Hike?> {
            inner.saveWatchWalk(hikeId, title, startedAtEpochMillis, endedAtEpochMillis, prepared)
            throw ProcessDied()
        }
    }

    private class ProcessDied : RuntimeException("The process died")

    /** A walk of thousands of points whose figures do not repeat, so it is several chunks even gzipped. */
    private fun longWalk(): WatchWalk {
        val random = Random(SEED)
        val points = (0 until LONG_WALK_POINTS).map { index ->
            RecordingPoint(
                latitude = 47.0 + index * 9.0 / METERS_PER_DEGREE + random.nextDouble() * 1e-6,
                longitude = 19.0 + random.nextDouble() * 1e-6,
                timestampEpochMillis = startMillis + index * 5_000L,
                horizontalAccuracyMeters = 3.0 + random.nextDouble(),
                elevationMeters = 500.0 + random.nextDouble() * 10.0,
                speedMps = 1.0 + random.nextDouble()
            )
        }
        return WatchWalk(
            id = "long-walk",
            startedAtEpochMillis = startMillis,
            endedAtEpochMillis = startMillis + LONG_WALK_POINTS * 5_000L,
            trailName = null,
            points = points
        )
    }

    private companion object {
        const val WATCH = "watch-node"
        const val PHONE_VERSION = 12L
        const val METERS_PER_DEGREE = 111_195.0
        const val LONG_WALK_POINTS = 6_000
        const val SEED = 93L
    }
}
