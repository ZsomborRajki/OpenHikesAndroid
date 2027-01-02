package app.openhikes.core.network

import app.openhikes.core.common.offline.OfflineCountryDigest
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Cache
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HttpOfflineCountryServerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun fetchesCountryCatalogAndResumesPartialDownloadWithRangeHeader() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fullPayload = "0123456789abcdefghijklmnopqrstuvwxyz".encodeToByteArray()
        val seenRanges = mutableListOf<String?>()
        server.dispatcher = payloadDispatcher(fullPayload, seenRanges)

        val countryServer = createCountryServer(dispatcher)
        assertThat(countryServer.fetchManifest().readableCountries).hasSize(10)

        val file = sampleFile(fullPayload)
        val partial = File(tempFolder.root, "AT-20261117.pmtiles.part").apply {
            writeBytes(fullPayload.copyOfRange(0, 10))
        }
        val destination = File(tempFolder.root, "AT-20261117.pmtiles")
        val progressSteps = mutableListOf<Long>()

        val status = countryServer.downloadFile(file, partial, destination) { progressSteps.add(it) }

        assertThat(status).isEqualTo(OfflineFileTransferStatus.COMPLETE)
        assertThat(seenRanges).containsExactly("bytes=10-")
        assertThat(destination.readBytes()).isEqualTo(fullPayload)
        assertThat(partial.exists()).isFalse()
        assertThat(progressSteps.last()).isEqualTo(fullPayload.size.toLong())
    }

    @Test
    fun aCatalogTooLongIsAFailureTheHttpCacheDoesNotKeep() = runTest {
        val limit = HttpOfflineCountryServer.MAX_MANIFEST_BYTES
        for (length in listOf(limit + 1, limit)) {
            server.enqueue(
                paddedAnswer(TestFixtures.offlineCountriesSeedJson(), length)
                    .addHeader("Cache-Control", "max-age=3600")
                    .build()
            )
        }
        Cache(tempFolder.root, limit).use { cache ->
            val countryServer = createCountryServer(
                StandardTestDispatcher(testScheduler),
                OkHttpClient.Builder().cache(cache).build()
            )

            assertThat(runCatching { countryServer.fetchManifest() }.exceptionOrNull())
                .isInstanceOf(IOException::class.java)
            assertThat(server.requestCount).isEqualTo(1)

            assertThat(countryServer.fetchManifest().readableCountries).hasSize(10)
            assertThat(server.requestCount).isEqualTo(2)
        }
    }

    @Test
    fun boundedSliceRequestsPreservePartialFileAndResumeToCompletion() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fullPayload = "0123456789abcdefghijklmnopqrstuvwxyz".encodeToByteArray()
        val seenRanges = mutableListOf<String?>()
        server.dispatcher = payloadDispatcher(fullPayload, seenRanges)

        val countryServer = createCountryServer(dispatcher)
        val file = sampleFile(fullPayload)
        val partial = File(tempFolder.root, "AT-20261117.pmtiles.part")
        val destination = File(tempFolder.root, "AT-20261117.pmtiles")

        val firstStatus = countryServer.downloadFile(
            file = file,
            partialFile = partial,
            destinationFile = destination,
            maxBytesToTransfer = 16L
        ) {}
        assertThat(firstStatus).isEqualTo(OfflineFileTransferStatus.PARTIAL_SLICE)
        assertThat(partial.length()).isEqualTo(16L)
        assertThat(destination.exists()).isFalse()

        val secondStatus = countryServer.downloadFile(
            file = file,
            partialFile = partial,
            destinationFile = destination,
            maxBytesToTransfer = 100L
        ) {}
        assertThat(secondStatus).isEqualTo(OfflineFileTransferStatus.COMPLETE)
        assertThat(seenRanges).containsExactly("bytes=0-15", "bytes=16-").inOrder()
        assertThat(destination.readBytes()).isEqualTo(fullPayload)
    }

    @Test
    fun malformedCatalogJsonThrowsRecoverableIOException() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse.Builder()
                .code(200)
                .body("""{"version": 1, "countries": [""")
                .build()
        }
        val countryServer = createCountryServer(dispatcher)

        val failure = runCatching { countryServer.fetchManifest() }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IOException::class.java)
    }

    @Test
    fun interruptedTransferPreservesPartialFile() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fullPayload = "0123456789abcdefghijklmnopqrstuvwxyz".encodeToByteArray()
        server.dispatcher = payloadDispatcher(fullPayload, mutableListOf())
        val countryServer = createCountryServer(dispatcher)
        val file = sampleFile(fullPayload)
        val partial = File(tempFolder.root, "AT-20261117.pmtiles.part")
        val destination = File(tempFolder.root, "AT-20261117.pmtiles")

        val status = countryServer.downloadFile(
            file = file,
            partialFile = partial,
            destinationFile = destination,
            shouldContinue = { false }
        ) {}
        assertThat(status).isEqualTo(OfflineFileTransferStatus.INTERRUPTED)
        assertThat(destination.exists()).isFalse()
        assertThat(
            assertThrows(IllegalArgumentException::class.java) {
                countryServer.fileUrl(file.copy(path = "countries/../../evil.pmtiles"))
            }
        ).isNotNull()
    }

    @Test
    fun initialFullDownloadWithoutRangeHeaderSucceedsAndPromotesFile() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fullPayload = ByteArray(64) { index -> ('A'.code + (index % 26)).toByte() }
        val seenRanges = mutableListOf<String?>()
        server.dispatcher = payloadDispatcher(fullPayload, seenRanges)

        val countryServer = createCountryServer(dispatcher)
        val file = sampleFile(fullPayload)
        val partial = File(tempFolder.root, "AT-20261117.pmtiles.part")
        val destination = File(tempFolder.root, "AT-20261117.pmtiles")
        val progressSteps = mutableListOf<Long>()

        val status = countryServer.downloadFile(file, partial, destination) { progressSteps.add(it) }

        assertThat(status).isEqualTo(OfflineFileTransferStatus.COMPLETE)
        assertThat(seenRanges).containsExactly(null)
        assertThat(destination.readBytes()).isEqualTo(fullPayload)
        assertThat(partial.exists()).isFalse()
        assertThat(progressSteps.last()).isEqualTo(fullPayload.size.toLong())
    }

    @Test
    fun multiSliceResumeAcrossFullFileIncludingSubBufferFinalSliceCompletesCleanly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fullPayload = ByteArray(53) { index -> (index * 7 + 3).toByte() }
        val seenRanges = mutableListOf<String?>()
        server.dispatcher = payloadDispatcher(fullPayload, seenRanges)

        val countryServer = createCountryServer(dispatcher)
        val file = sampleFile(fullPayload)
        val partial = File(tempFolder.root, "AT-20261117.pmtiles.part")
        val destination = File(tempFolder.root, "AT-20261117.pmtiles")

        val statuses = mutableListOf<OfflineFileTransferStatus>()
        val partialSizes = mutableListOf<Long>()
        repeat(4) {
            val status = countryServer.downloadFile(
                file = file,
                partialFile = partial,
                destinationFile = destination,
                maxBytesToTransfer = 16L
            ) {}
            statuses.add(status)
            if (partial.exists()) partialSizes.add(partial.length())
        }

        assertThat(statuses).containsExactly(
            OfflineFileTransferStatus.PARTIAL_SLICE,
            OfflineFileTransferStatus.PARTIAL_SLICE,
            OfflineFileTransferStatus.PARTIAL_SLICE,
            OfflineFileTransferStatus.COMPLETE
        ).inOrder()
        assertThat(partialSizes).containsExactly(16L, 32L, 48L).inOrder()
        assertThat(seenRanges).containsExactly("bytes=0-15", "bytes=16-31", "bytes=32-47", "bytes=48-").inOrder()
        assertThat(destination.readBytes()).isEqualTo(fullPayload)
        assertThat(partial.exists()).isFalse()
    }

    @Test
    fun readBudgetCapsSmallSliceEvenWhenServerSendsFullRangeBody() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val payload = ByteArray(64) { it.toByte() }
        server.dispatcher = singleResponseDispatcher(
            MockResponse.Builder()
                .code(206)
                .addHeader("Content-Range", "bytes 0-${payload.size - 1}/${payload.size}")
                .body(Buffer().write(payload))
                .build()
        )
        val countryServer = createCountryServer(dispatcher)
        val partial = File(tempFolder.root, "small.pmtiles.part")
        val destination = File(tempFolder.root, "small.pmtiles")

        val status = countryServer.downloadFile(
            file = sampleFile(payload),
            partialFile = partial,
            destinationFile = destination,
            maxBytesToTransfer = 16L
        ) {}

        assertThat(status).isEqualTo(OfflineFileTransferStatus.PARTIAL_SLICE)
        assertThat(partial.readBytes()).isEqualTo(payload.copyOfRange(0, 16))
        assertThat(destination.exists()).isFalse()
    }

    @Test
    fun readBudgetCapsSubBufferTailAcrossMultiBufferSliceAndResumesToCompletion() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val payload = ByteArray(100_000) { (it % 251).toByte() }
        val budgetWithSubBufferTail = 65_536L + 17L
        val seenRanges = mutableListOf<String?>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.headers["Range"]
                seenRanges.add(range)
                val start = range?.removePrefix("bytes=")?.substringBefore("-")?.toInt() ?: 0
                val tail = payload.copyOfRange(start, payload.size)
                return MockResponse.Builder()
                    .code(206)
                    .addHeader("Content-Range", "bytes $start-${payload.size - 1}/${payload.size}")
                    .body(Buffer().write(tail))
                    .build()
            }
        }
        val countryServer = createCountryServer(dispatcher)
        val file = sampleFile(payload)
        val partial = File(tempFolder.root, "large.pmtiles.part")
        val destination = File(tempFolder.root, "large.pmtiles")

        val first = countryServer.downloadFile(file, partial, destination, budgetWithSubBufferTail) {}
        assertThat(first).isEqualTo(OfflineFileTransferStatus.PARTIAL_SLICE)
        assertThat(partial.length()).isEqualTo(budgetWithSubBufferTail)
        assertThat(destination.exists()).isFalse()

        val second = countryServer.downloadFile(file, partial, destination, budgetWithSubBufferTail) {}
        assertThat(second).isEqualTo(OfflineFileTransferStatus.COMPLETE)
        assertThat(seenRanges).containsExactly(
            "bytes=0-${budgetWithSubBufferTail - 1}",
            "bytes=$budgetWithSubBufferTail-"
        ).inOrder()
        assertThat(destination.readBytes()).isEqualTo(payload)
    }

    @Test
    fun serverReturningShorterValid206SubRangeAdvancesByRangeLengthOnly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val payload = ByteArray(64) { (it + 5).toByte() }
        server.dispatcher = singleResponseDispatcher(
            MockResponse.Builder()
                .code(206)
                .addHeader("Content-Range", "bytes 16-23/64")
                .body(Buffer().write(payload.copyOfRange(16, 24)))
                .build()
        )
        val countryServer = createCountryServer(dispatcher)
        val partial = File(tempFolder.root, "AT-20261117.pmtiles.part").apply {
            writeBytes(payload.copyOfRange(0, 16))
        }
        val destination = File(tempFolder.root, "AT-20261117.pmtiles")

        val status = countryServer.downloadFile(
            file = sampleFile(payload),
            partialFile = partial,
            destinationFile = destination,
            maxBytesToTransfer = 16L
        ) {}

        assertThat(status).isEqualTo(OfflineFileTransferStatus.PARTIAL_SLICE)
        assertThat(partial.readBytes()).isEqualTo(payload.copyOfRange(0, 24))
        assertThat(destination.exists()).isFalse()
    }

    @Test
    fun ignoredRangeReturning200FailsWithoutDestroyingUsablePrefixAndRecoversOnValid206() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fullPayload = ByteArray(64) { index -> (index + 1).toByte() }
        val seenRanges = mutableListOf<String?>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seenRanges.add(request.headers["Range"])
                return MockResponse.Builder()
                    .code(200)
                    .chunkedBody(Buffer().write(fullPayload), maxChunkSize = 16)
                    .build()
            }
        }
        val countryServer = createCountryServer(dispatcher)
        val file = sampleFile(fullPayload)
        val partial = File(tempFolder.root, "AT-20261117.pmtiles.part")
        val destination = File(tempFolder.root, "AT-20261117.pmtiles")

        val initialFailure = runCatching {
            countryServer.downloadFile(file, partial, destination, maxBytesToTransfer = 16L) {}
        }.exceptionOrNull()
        assertThat(initialFailure).isInstanceOf(IOException::class.java)
        assertThat(partial.exists()).isFalse()

        val usablePrefix = fullPayload.copyOfRange(0, 16)
        partial.writeBytes(usablePrefix)
        val progressOnRejectedResume = mutableListOf<Long>()
        val slicedFailure = runCatching {
            countryServer.downloadFile(file, partial, destination, maxBytesToTransfer = 16L) {
                progressOnRejectedResume.add(it)
            }
        }.exceptionOrNull()
        val openResumeFailure = runCatching {
            countryServer.downloadFile(file, partial, destination) {}
        }.exceptionOrNull()

        assertThat(slicedFailure).isInstanceOf(IOException::class.java)
        assertThat(openResumeFailure).isInstanceOf(IOException::class.java)
        assertThat(partial.readBytes()).isEqualTo(usablePrefix)
        assertThat(destination.exists()).isFalse()
        assertThat(progressOnRejectedResume).isEmpty()
        assertThat(seenRanges).containsExactly("bytes=0-15", "bytes=16-31", "bytes=16-").inOrder()

        val recoveryRanges = mutableListOf<String?>()
        server.dispatcher = payloadDispatcher(fullPayload, recoveryRanges)
        repeat(3) { countryServer.downloadFile(file, partial, destination, maxBytesToTransfer = 16L) {} }
        assertThat(recoveryRanges).containsExactly("bytes=16-31", "bytes=32-47", "bytes=48-").inOrder()
        assertThat(destination.readBytes()).isEqualTo(fullPayload)
    }

    @Test
    fun invalid206ContentRangeOrStatusFailsWithoutDestroyingUsablePrefix() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fullPayload = ByteArray(64) { index -> (index + 10).toByte() }
        val usablePrefix = fullPayload.copyOfRange(0, 16)
        val slicePayload = fullPayload.copyOfRange(16, 32)
        val countryServer = createCountryServer(dispatcher)
        val file = sampleFile(fullPayload)
        val partial = File(tempFolder.root, "AT-20261117.pmtiles.part")
        val destination = File(tempFolder.root, "AT-20261117.pmtiles")

        for (badResponse in invalidRangedResponses(fullPayload, slicePayload)) {
            partial.writeBytes(usablePrefix)
            server.dispatcher = singleResponseDispatcher(badResponse)
            val failure = runCatching {
                countryServer.downloadFile(file, partial, destination, maxBytesToTransfer = 16L) {}
            }.exceptionOrNull()
            assertThat(failure).isInstanceOf(IOException::class.java)
            assertThat(partial.readBytes()).isEqualTo(usablePrefix)
            assertThat(destination.exists()).isFalse()
        }
    }

    @Test
    fun invalidUnrangedResponsesFailWithoutCreatingPartialOrDestination() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fullPayload = ByteArray(64) { index -> (index + 10).toByte() }
        val countryServer = createCountryServer(dispatcher)
        val file = sampleFile(fullPayload)
        val partial = File(tempFolder.root, "AT-20261117.pmtiles.part")
        val destination = File(tempFolder.root, "AT-20261117.pmtiles")
        val badUnrangedResponses = listOf(
            MockResponse.Builder().code(206)
                .addHeader("Content-Range", "bytes 0-63/64")
                .body(Buffer().write(fullPayload)).build(),
            MockResponse.Builder().code(200)
                .body(Buffer().write(fullPayload.copyOfRange(0, 32))).build()
        )

        for (badResponse in badUnrangedResponses) {
            server.dispatcher = singleResponseDispatcher(badResponse)
            val failure = runCatching {
                countryServer.downloadFile(file, partial, destination) {}
            }.exceptionOrNull()
            assertThat(failure).isInstanceOf(IOException::class.java)
            assertThat(partial.exists()).isFalse()
            assertThat(destination.exists()).isFalse()
        }
    }

    @Test
    fun prematureEofOnRangedOrFullResponseThrowsIOExceptionAndNeverPromotes() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fullPayload = ByteArray(64) { index -> (index + 20).toByte() }
        val usablePrefix = fullPayload.copyOfRange(0, 16)
        val countryServer = createCountryServer(dispatcher)
        val file = sampleFile(fullPayload)
        val partial = File(tempFolder.root, "AT-20261117.pmtiles.part")
        val destination = File(tempFolder.root, "AT-20261117.pmtiles")

        partial.writeBytes(usablePrefix)
        server.dispatcher = singleResponseDispatcher(
            MockResponse.Builder().code(206)
                .addHeader("Content-Range", "bytes 16-31/64")
                .chunkedBody(Buffer(), maxChunkSize = 16).build()
        )
        val zeroByteFailure = runCatching {
            countryServer.downloadFile(file, partial, destination, maxBytesToTransfer = 16L) {}
        }.exceptionOrNull()
        assertThat(zeroByteFailure).isInstanceOf(IOException::class.java)
        assertThat(partial.readBytes()).isEqualTo(usablePrefix)
        assertThat(destination.exists()).isFalse()

        server.dispatcher = singleResponseDispatcher(
            MockResponse.Builder().code(206)
                .addHeader("Content-Range", "bytes 16-31/64")
                .chunkedBody(Buffer().write(fullPayload.copyOfRange(16, 22)), maxChunkSize = 6).build()
        )
        val midSliceFailure = runCatching {
            countryServer.downloadFile(file, partial, destination, maxBytesToTransfer = 16L) {}
        }.exceptionOrNull()
        assertThat(midSliceFailure).isInstanceOf(IOException::class.java)
        assertThat(partial.readBytes()).isEqualTo(fullPayload.copyOfRange(0, 22))
        assertThat(destination.exists()).isFalse()

        partial.delete()
        server.dispatcher = singleResponseDispatcher(
            MockResponse.Builder().code(200)
                .chunkedBody(Buffer().write(fullPayload.copyOfRange(0, 40)), maxChunkSize = 16).build()
        )
        val truncatedFullFailure = runCatching {
            countryServer.downloadFile(file, partial, destination) {}
        }.exceptionOrNull()
        assertThat(truncatedFullFailure).isInstanceOf(IOException::class.java)
        assertThat(destination.exists()).isFalse()
    }

    @Test
    fun unreadBodiesAreCanceledInsteadOfDrainedWhileFullyReadBodiesKeepTheConnection() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val payload = ByteArray(1024 * 1024) { (it % 253).toByte() }
        val exchangeIndexes = mutableListOf<Int>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                exchangeIndexes.add(request.exchangeIndex)
                return when (request.headers["Range"]) {
                    "bytes=0-15" -> MockResponse.Builder().code(206)
                        .addHeader("Content-Range", "bytes 0-${payload.size - 1}/${payload.size}")
                        .body(Buffer().write(payload)).build()

                    "bytes=16-31" -> MockResponse.Builder().code(200)
                        .body(Buffer().write(payload)).build()

                    else -> MockResponse.Builder().code(206)
                        .addHeader("Content-Range", "bytes 16-31/${payload.size}")
                        .body(Buffer().write(payload.copyOfRange(16, 32))).build()
                }
            }
        }
        val canceledCalls = AtomicInteger()
        val countryServer = createCountryServer(
            dispatcher,
            OkHttpClient.Builder()
                .eventListener(
                    object : EventListener() {
                        override fun canceled(call: Call) {
                            canceledCalls.incrementAndGet()
                        }
                    }
                )
                .build()
        )
        val file = sampleFile(payload)
        val partial = File(tempFolder.root, "AT-20261117.pmtiles.part")
        val destination = File(tempFolder.root, "AT-20261117.pmtiles")

        val oversizedSlice = countryServer.downloadFile(file, partial, destination, maxBytesToTransfer = 16L) {}
        assertThat(oversizedSlice).isEqualTo(OfflineFileTransferStatus.PARTIAL_SLICE)
        assertThat(canceledCalls.get()).isEqualTo(1)

        val ignoredRange = runCatching {
            countryServer.downloadFile(file, partial, destination, maxBytesToTransfer = 16L) {}
        }.exceptionOrNull()
        assertThat(ignoredRange).isInstanceOf(IOException::class.java)
        assertThat(canceledCalls.get()).isEqualTo(2)

        val exactSlices = List(2) {
            partial.writeBytes(payload.copyOfRange(0, 16))
            countryServer.downloadFile(file, partial, destination, maxBytesToTransfer = 32L) {}
        }
        assertThat(exactSlices).containsExactly(
            OfflineFileTransferStatus.PARTIAL_SLICE,
            OfflineFileTransferStatus.PARTIAL_SLICE
        )
        assertThat(canceledCalls.get()).isEqualTo(2)
        assertThat(partial.readBytes()).isEqualTo(payload.copyOfRange(0, 32))
        // A drained body would have returned its socket to the pool; a canceled one never does.
        assertThat(exchangeIndexes).containsExactly(0, 0, 0, 1).inOrder()
    }

    @Test
    fun cancellingDownloadBeforeHeadersCancelsOkHttpCallAndPreservesExistingPartial() = runBlocking {
        val fullPayload = ByteArray(128) { it.toByte() }
        val existingPrefix = fullPayload.copyOfRange(0, 16)
        val partial = File(tempFolder.root, "AT-20261117.pmtiles.part").apply { writeBytes(existingPrefix) }
        val destination = File(tempFolder.root, "AT-20261117.pmtiles")

        StalledHttpServer.withTestIoDispatcher { ioDispatcher ->
            StalledHttpServer.stallBeforeHeaders().use { stalled ->
                val countryServer = stalledCountryServer(stalled, ioDispatcher)
                val job = async(ioDispatcher) {
                    countryServer.downloadFile(sampleFile(fullPayload), partial, destination) {}
                }
                stalled.assertCancelReleasesStalledRead(job)
                assertThat(partial.readBytes()).isEqualTo(existingPrefix)
                assertThat(destination.exists()).isFalse()
            }
        }
    }

    @Test
    fun cancellingDownloadMidwayThroughBodyCancelsOkHttpCallAndPreservesWrittenPartial() = runBlocking {
        val fullPayload = ByteArray(128) { it.toByte() }
        val firstChunk = fullPayload.copyOfRange(0, 32)
        val partial = File(tempFolder.root, "AT-20261117.pmtiles.part")
        val destination = File(tempFolder.root, "AT-20261117.pmtiles")

        StalledHttpServer.withTestIoDispatcher { ioDispatcher ->
            StalledHttpServer.stallMidBody(firstChunk, fullPayload.size).use { stalled ->
                val countryServer = stalledCountryServer(stalled, ioDispatcher)
                val job = async(ioDispatcher) {
                    countryServer.downloadFile(sampleFile(fullPayload), partial, destination) {}
                }
                stalled.assertCancelReleasesStalledRead(job)
                assertThat(partial.readBytes()).isEqualTo(firstChunk)
                assertThat(destination.exists()).isFalse()
            }
        }
    }

    @Test
    fun cancellingAfterTheLastByteStillPromotesTheWholeFile() = runBlocking {
        val payload = ByteArray(128) { it.toByte() }
        val partial = File(tempFolder.root, "AT-20261117.pmtiles.part")
        val destination = File(tempFolder.root, "AT-20261117.pmtiles")
        server.dispatcher = singleResponseDispatcher(
            MockResponse.Builder().code(200).body(Buffer().write(payload)).build()
        )
        val lastByteWritten = CountDownLatch(1)
        val releaseProgress = CountDownLatch(1)

        StalledHttpServer.withTestIoDispatcher { ioDispatcher ->
            val countryServer = createCountryServer(ioDispatcher)
            val job = async(ioDispatcher) {
                countryServer.downloadFile(sampleFile(payload), partial, destination) { written ->
                    if (written == payload.size.toLong()) {
                        lastByteWritten.countDown()
                        releaseProgress.await(5, TimeUnit.SECONDS)
                    }
                }
            }
            assertThat(lastByteWritten.await(5, TimeUnit.SECONDS)).isTrue()
            job.cancel()
            releaseProgress.countDown()
            val failure = withTimeout(5_000L) { runCatching { job.await() }.exceptionOrNull() }

            assertThat(failure).isInstanceOf(CancellationException::class.java)
            assertThat(partial.exists()).isFalse()
            assertThat(OfflineCountryDigest.isWhole(sampleFile(payload), destination)).isTrue()
            assertThat(server.requestCount).isEqualTo(1)
        }
    }

    @Test
    fun wholePartialLeftBehindIsPromotedWithoutAnotherRequest() = runTest {
        val payload = ByteArray(128) { it.toByte() }
        val partial = File(tempFolder.root, "AT-20261117.pmtiles.part").apply { writeBytes(payload) }
        val destination = File(tempFolder.root, "AT-20261117.pmtiles")
        val countryServer = createCountryServer(StandardTestDispatcher(testScheduler))

        val status = countryServer.downloadFile(sampleFile(payload), partial, destination) {}

        assertThat(status).isEqualTo(OfflineFileTransferStatus.COMPLETE)
        assertThat(partial.exists()).isFalse()
        assertThat(destination.readBytes()).isEqualTo(payload)
        assertThat(server.requestCount).isEqualTo(0)
    }

    private fun stalledCountryServer(
        stalled: StalledHttpServer,
        ioDispatcher: kotlinx.coroutines.CoroutineDispatcher
    ): HttpOfflineCountryServer {
        val okHttp = stalled.client()
        return HttpOfflineCountryServer(
            manifestClient = okHttp,
            downloadClient = okHttp,
            serverBaseUrl = stalled.baseUrl,
            ioDispatcher = ioDispatcher
        )
    }

    private fun invalidRangedResponses(fullPayload: ByteArray, slicePayload: ByteArray): List<MockResponse> = listOf(
        MockResponse.Builder().code(206).body(Buffer().write(slicePayload)).build(),
        MockResponse.Builder().code(206)
            .addHeader("Content-Range", "bytes bad-range/64")
            .body(Buffer().write(slicePayload)).build(),
        MockResponse.Builder().code(206)
            .addHeader("Content-Range", "items 16-31/64")
            .body(Buffer().write(slicePayload)).build(),
        MockResponse.Builder().code(206)
            .addHeader("Content-Range", "bytes 31-16/64")
            .body(Buffer().write(slicePayload)).build(),
        MockResponse.Builder().code(206)
            .addHeader("Content-Range", "bytes 16-64/64")
            .body(Buffer().write(slicePayload)).build(),
        MockResponse.Builder().code(206)
            .addHeader("Content-Range", "bytes 16-31/*")
            .body(Buffer().write(slicePayload)).build(),
        MockResponse.Builder().code(206)
            .addHeader("Content-Range", "bytes 0-15/64")
            .body(Buffer().write(fullPayload.copyOfRange(0, 16))).build(),
        MockResponse.Builder().code(206)
            .addHeader("Content-Range", "bytes 12-27/64")
            .body(Buffer().write(slicePayload)).build(),
        MockResponse.Builder().code(206)
            .addHeader("Content-Range", "bytes 20-35/64")
            .body(Buffer().write(slicePayload)).build(),
        MockResponse.Builder().code(206)
            .addHeader("Content-Range", "bytes 16-31/128")
            .body(Buffer().write(slicePayload)).build(),
        MockResponse.Builder().code(206)
            .addHeader("Content-Range", "bytes 16-31/64")
            .body(Buffer().write(fullPayload.copyOfRange(16, 48))).build(),
        MockResponse.Builder().code(416)
            .addHeader("Content-Range", "bytes */64")
            .build()
    )

    private fun singleResponseDispatcher(response: MockResponse): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse = response
    }

    private fun createCountryServer(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        okHttp: OkHttpClient = OkHttpClient()
    ): HttpOfflineCountryServer = HttpOfflineCountryServer(
        manifestClient = okHttp,
        downloadClient = okHttp,
        serverBaseUrl = server.url("/").toString(),
        ioDispatcher = dispatcher
    )

    private fun sampleFile(payload: ByteArray): OfflineCountryFile = OfflineCountryFile(
        role = OfflineFileRole.BASEMAP,
        path = "countries/AT-20261117.pmtiles",
        byteCount = payload.size.toLong(),
        sha256 = OfflineCountryDigest.sha256Hex(payload),
        minimumZoom = 0,
        maximumZoom = 14
    )

    private fun payloadDispatcher(fullPayload: ByteArray, seenRanges: MutableList<String?>): Dispatcher =
        object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.target) {
                "/countries/manifest.json" -> MockResponse.Builder()
                    .code(200)
                    .body(TestFixtures.offlineCountriesSeedJson())
                    .build()

                "/countries/AT-20261117.pmtiles" -> buildRangeResponse(
                    fullPayload,
                    request.headers["Range"],
                    seenRanges
                )
                else -> MockResponse.Builder().code(404).build()
            }
        }

    private fun buildRangeResponse(
        fullPayload: ByteArray,
        rangeHeader: String?,
        seenRanges: MutableList<String?>
    ): MockResponse {
        seenRanges.add(rangeHeader)
        if (rangeHeader == null) {
            return MockResponse.Builder().code(200).body(Buffer().write(fullPayload)).build()
        }
        val spec = rangeHeader.removePrefix("bytes=").split("-")
        val start = spec[0].toInt()
        val endInclusive = spec.getOrNull(1)?.takeIf { it.isNotEmpty() }?.toInt() ?: (fullPayload.size - 1)
        val slice = fullPayload.copyOfRange(start, endInclusive + 1)
        return MockResponse.Builder()
            .code(206)
            .addHeader("Content-Range", "bytes $start-$endInclusive/${fullPayload.size}")
            .body(Buffer().write(slice))
            .build()
    }
}
