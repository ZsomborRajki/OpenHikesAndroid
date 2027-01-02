package app.openhikes.core.network

import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.VectorTileArchiveManifest
import app.openhikes.core.model.VectorTileSource
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Who a read of the tile server's list answers, who may leave it, and what counts as one. */
@OptIn(ExperimentalCoroutinesApi::class)
class VectorTileArchivesManagerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val clock = TestClock()
    private val conditions = MutableStateFlow(TileNetworkConditions(isOnline = true))
    private val server = HeldManifests()
    private var afterDecision: () -> Unit = {}

    @Test
    fun aTileThatLeavesTheScreenLeavesTheListToTheOthers() = runTest {
        val manager = manager()
        val retired = manager.source()
        val first = async { manager.movedFrom(retired) }
        runCurrent()
        val waiting = async { manager.movedFrom(retired) }
        runCurrent()

        // Joined while the list is still held back: it stops waiting at once.
        first.cancelAndJoin()
        val second = async { manager.movedFrom(retired) }
        runCurrent()
        assertThat(waiting.isCompleted).isFalse()
        assertThat(second.isCompleted).isFalse()

        server.list.complete(MOVED)
        assertThat(waiting.await()).isTrue()
        assertThat(second.await()).isTrue()
        assertThat(manager.source().basemapArchiveName).isEqualTo(NEW_ARCHIVE)
        assertThat(manager.lastReadFailed).isFalse()
        assertThat(server.reads).isEqualTo(1)
    }

    @Test
    fun aRotationDuringTheHourlyRefreshLeavesItToTheNextScreen() = runTest {
        val manager = manager()
        val beforeRotation = launch { manager.refresh() }
        runCurrent()
        beforeRotation.cancelAndJoin()
        assertThat(manager.lastReadFailed).isFalse()

        val afterRotation = async { manager.refresh() }
        runCurrent()
        server.list.complete(MOVED)

        assertThat(afterRotation.await()).isTrue()
        assertThat(manager.source().basemapArchiveName).isEqualTo(NEW_ARCHIVE)
        assertThat(server.reads).isEqualTo(1)
    }

    @Test
    fun aListNobodyWaitsForAnyLongerIsAdoptedAndCountsForTheHour() = runTest {
        val manager = manager()
        val refresh = launch { manager.refresh() }
        runCurrent()
        refresh.cancelAndJoin()

        server.list.complete(MOVED)
        runCurrent()

        assertThat(manager.source().basemapArchiveName).isEqualTo(NEW_ARCHIVE)
        clock.advanceBy(Duration.ofMillis(VectorTileArchivesManager.FOREGROUND_REFRESH_INTERVAL_MILLIS - 1L))
        assertThat(manager.refresh()).isFalse()
        assertThat(server.reads).isEqualTo(1)
        clock.advanceBy(Duration.ofMillis(1L))
        assertThat(manager.refresh()).isTrue()
        assertThat(server.reads).isEqualTo(2)
    }

    @Test
    fun aFailedReadAnswersEveryTileThatWaitsAndIsNotRepeatedForAMinute() = runTest {
        val manager = manager()
        val retired = manager.source()
        val tiles = List(5) { async { manager.movedFrom(retired) } }
        runCurrent()
        server.list.completeExceptionally(IOException("The server did not answer"))

        assertThat(tiles.awaitAll()).containsExactly(false, false, false, false, false)
        assertThat(manager.lastReadFailed).isTrue()

        server.list = CompletableDeferred(MOVED)
        clock.advanceBy(Duration.ofMillis(VectorTileArchivesManager.RETIRED_REFRESH_INTERVAL_MILLIS - 1L))
        assertThat(manager.movedFrom(retired)).isFalse()
        assertThat(server.reads).isEqualTo(1)
        clock.advanceBy(Duration.ofMillis(1L))
        assertThat(manager.movedFrom(retired)).isTrue()
        assertThat(manager.lastReadFailed).isFalse()
        assertThat(server.reads).isEqualTo(2)
    }

    @Test
    fun aClockSetBackHoldsOffNeitherTheHourlyReadNorTheOneForARetiredArchive() = runTest {
        val manager = manager()
        val retired = manager.source()
        server.list.completeExceptionally(IOException("The server did not answer"))
        assertThat(manager.refresh()).isFalse()

        clock.set(clock.now().minus(Duration.ofDays(1)))
        clock.advanceBy(Duration.ofMillis(VectorTileArchivesManager.RETIRED_REFRESH_INTERVAL_MILLIS))
        assertThat(manager.movedFrom(retired)).isFalse()
        assertThat(server.reads).isEqualTo(2)

        server.list = CompletableDeferred(MOVED)
        clock.set(clock.now().minus(Duration.ofDays(1)))
        clock.advanceBy(Duration.ofMillis(VectorTileArchivesManager.FOREGROUND_REFRESH_INTERVAL_MILLIS))
        assertThat(manager.refresh()).isTrue()
        assertThat(server.reads).isEqualTo(3)
    }

    @Test
    fun withNoConnectionTheServerIsNotAskedAndItIsAskedAtOnceWhenThereIsOne() = runTest {
        val manager = manager()
        val retired = manager.source()
        server.list.complete(MOVED)
        conditions.value = TileNetworkConditions(isOnline = false)

        repeat(3) { assertThat(manager.movedFrom(retired)).isFalse() }
        assertThat(manager.lastReadFailed).isTrue()
        assertThat(server.reads).isEqualTo(0)

        conditions.value = TileNetworkConditions(isOnline = true)
        assertThat(manager.movedFrom(retired)).isTrue()
        assertThat(server.reads).isEqualTo(1)
    }

    @Test
    fun aTileRefusedTheNetworkDoesNotAnswerForTheOneThatWaitsWithIt() = runTest {
        val manager = manager()
        val retired = manager.source()
        server.list.complete(MOVED)
        conditions.value = TileNetworkConditions(isOnline = false)
        afterDecision = { conditions.value = TileNetworkConditions(isOnline = true) }

        val refused = async { manager.movedFrom(retired) }
        val backOnline = async { manager.movedFrom(retired) }
        refused.join()

        assertThat(backOnline.await()).isTrue()
        assertThat(manager.lastReadFailed).isFalse()
        assertThat(server.reads).isEqualTo(1)
    }

    @Test
    fun aReadThatIsItselfCancelledIsNotRecordedAsOne() = runTest {
        val manager = manager()
        val interrupted = async { manager.refresh() }
        runCurrent()
        server.list.cancel()
        interrupted.join()

        assertThat(interrupted.isCancelled).isTrue()
        assertThat(manager.lastReadFailed).isFalse()
        server.list = CompletableDeferred(MOVED)
        assertThat(manager.refresh()).isTrue()
        assertThat(server.reads).isEqualTo(2)
    }

    @Test
    fun aCallThatFailsBecauseItsScopeEndedIsNotRecordedAsAFailedRead() = runTest {
        val application = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val manager = manager(application)
        server.isBlocking = true
        val waiting = async { manager.refresh() }
        runCurrent()

        application.cancel()
        server.list.completeExceptionally(IOException("Canceled"))
        waiting.join()
        application.coroutineContext.job.join()

        assertThat(waiting.isCancelled).isTrue()
        assertThat(manager.lastReadFailed).isFalse()
    }

    private fun TestScope.manager(application: CoroutineScope = backgroundScope) = VectorTileArchivesManager(
        manifestDataSource = server,
        tileNetworkPolicy = policy,
        clock = clock,
        serverBaseUrl = "https://tiles.invalid",
        stateFile = File(tempFolder.root, VectorTileArchivesManager.STATE_FILE_NAME),
        ioDispatcher = StandardTestDispatcher(testScheduler),
        applicationScope = application
    )

    private fun VectorTileArchivesManager.source(): VectorTileSource = checkNotNull(activeSource.value)

    private val policy = object : TileNetworkPolicy {
        override val conditions: StateFlow<TileNetworkConditions> = this@VectorTileArchivesManagerTest.conditions
        override val allowsInteractiveRequests: StateFlow<Boolean> = MutableStateFlow(true)
        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, conditions.value).also { afterDecision() }
    }

    /** The server's list, held back until [list] is completed. */
    private class HeldManifests : VectorTileManifestDataSource {
        var list = CompletableDeferred<VectorTileArchiveManifest>()
        var reads = 0

        /** As a call that blocks its thread: a cancellation does not end it, only [list] does. */
        var isBlocking = false

        override suspend fun fetchManifest(): VectorTileArchiveManifest {
            reads++
            return if (isBlocking) withContext(NonCancellable) { list.await() } else list.await()
        }
    }

    private companion object {
        const val NEW_ARCHIVE = "planet-20261220"
        val MOVED = VectorTileArchiveManifest(
            version = VectorTileArchiveManifest.CURRENT_VERSION,
            revision = 1_000,
            basemaps = listOf(VectorTileArchiveManifest.BasemapArchive(NEW_ARCHIVE, schema = 4, maximumZoom = 15)),
            extras = emptyList()
        )
    }
}
