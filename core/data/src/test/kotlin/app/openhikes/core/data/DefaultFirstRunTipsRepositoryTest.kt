package app.openhikes.core.data

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.datastore.FirstRunTipsStore
import app.openhikes.core.model.CreationTipsAudience
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.FirstRunTipsState
import app.openhikes.core.model.FirstRunTipsStorageSnapshot
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultFirstRunTipsRepositoryTest {
    @Test
    fun uiTestLaunchWithoutOptInStaysDisabledAndNeverTouchesStore() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = InMemoryFirstRunTipsStore()
        val holder = LaunchConfigHolder(LaunchConfig(isUiTesting = true, showsTips = false))
        val repository = DefaultFirstRunTipsRepository(store, holder, backgroundScope, dispatcher)

        runCurrent()
        repository.onLibraryObserved(holdsAHike = false)
        runCurrent()

        assertThat(repository.state.value).isEqualTo(FirstRunTipsState.Disabled)
        assertThat(store.readCalls).isEqualTo(0)
        assertThat(store.writeCalls).isEqualTo(0)
    }

    @Test
    fun launchConfigFlippingToFreshTipsLoadsStoreAndAppliesBufferedLibraryObservation() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = InMemoryFirstRunTipsStore()
        val holder = LaunchConfigHolder(LaunchConfig(isUiTesting = true, showsTips = false))
        val repository = DefaultFirstRunTipsRepository(store, holder, backgroundScope, dispatcher)

        runCurrent()
        repository.onLibraryObserved(holdsAHike = false)
        runCurrent()
        assertThat(repository.state.value.isEnabled).isFalse()

        holder.mergeWith { it.copy(showsTips = true) }
        runCurrent()

        assertThat(repository.state.value.isEnabled).isTrue()
        assertThat(repository.state.value.currentMainTip).isEqualTo(FirstRunTip.RECORD_HIKE)
        assertThat(repository.state.value.audience.wantsTips).isTrue()
        assertThat(store.readCalls).isEqualTo(1)
    }

    @Test
    fun storeReadFailureDisablesTipsPermanently() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = InMemoryFirstRunTipsStore(failReads = true)
        val holder = LaunchConfigHolder(LaunchConfig.Production)
        val repository = DefaultFirstRunTipsRepository(store, holder, backgroundScope, dispatcher)

        runCurrent()
        repository.onLibraryObserved(holdsAHike = false)
        runCurrent()

        assertThat(repository.state.value).isEqualTo(FirstRunTipsState.Disabled)
        assertThat(store.readCalls).isEqualTo(1)
        assertThat(store.writeCalls).isEqualTo(0)
    }

    @Test
    fun existingHikerRetiresBothCreationTipsAndAdvancesToCommunityTab() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = InMemoryFirstRunTipsStore()
        val holder = LaunchConfigHolder(LaunchConfig.Production)
        val repository = DefaultFirstRunTipsRepository(store, holder, backgroundScope, dispatcher)

        runCurrent()
        assertThat(repository.state.value.audience.wantsTips).isFalse()

        repository.onLibraryObserved(holdsAHike = true)
        runCurrent()

        assertThat(repository.state.value.currentMainTip).isEqualTo(FirstRunTip.COMMUNITY_TAB)
        assertThat(repository.state.value.retiredTips).containsExactly(
            FirstRunTip.RECORD_HIKE,
            FirstRunTip.MAKE_TRAIL
        )
        assertThat(store.snapshot.retiredTips).containsExactly(
            FirstRunTip.RECORD_HIKE,
            FirstRunTip.MAKE_TRAIL
        )
    }

    @Test
    fun firstHikeStartedFromToolbarPersistsNewHikerAndKeepsMakeTrailEligibleAcrossRelaunch() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = InMemoryFirstRunTipsStore()
        val holder = LaunchConfigHolder(LaunchConfig.Production)
        val firstLaunch = DefaultFirstRunTipsRepository(store, holder, backgroundScope, dispatcher)

        runCurrent()
        firstLaunch.onLibraryObserved(holdsAHike = false)
        runCurrent()
        assertThat(firstLaunch.state.value.currentMainTip).isEqualTo(FirstRunTip.RECORD_HIKE)

        firstLaunch.onCreationPillUsed(FirstRunTip.RECORD_HIKE)
        firstLaunch.onLibraryObserved(holdsAHike = true)
        runCurrent()

        assertThat(firstLaunch.state.value.audience.isNewHiker).isTrue()
        assertThat(firstLaunch.state.value.audience.wantsTips).isTrue()
        assertThat(firstLaunch.state.value.currentMainTip).isEqualTo(FirstRunTip.MAKE_TRAIL)
        assertThat(store.snapshot.isNewHiker).isTrue()

        val relaunch = DefaultFirstRunTipsRepository(store, holder, backgroundScope, dispatcher)
        runCurrent()
        relaunch.onLibraryObserved(holdsAHike = true)
        runCurrent()

        assertThat(relaunch.state.value.audience).isEqualTo(
            CreationTipsAudience(
                isNewHiker = true,
                library = CreationTipsAudience.LibraryStatus.HAS_HIKES
            )
        )
        assertThat(relaunch.state.value.audience.wantsTips).isTrue()
        assertThat(relaunch.state.value.currentMainTip).isEqualTo(FirstRunTip.MAKE_TRAIL)
    }

    @Test
    fun dismissAndMarkUsedAdvanceQueuesAndSurviveDiskWriteFailureInMemory() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = InMemoryFirstRunTipsStore(failWrites = true)
        val holder = LaunchConfigHolder(LaunchConfig.Production)
        val repository = DefaultFirstRunTipsRepository(store, holder, backgroundScope, dispatcher)

        runCurrent()
        assertThat(repository.state.value.currentRecordingTip).isEqualTo(FirstRunTip.ADD_PLACE)
        assertThat(repository.state.value.isDue(FirstRunTip.OFFLINE_MAPS)).isTrue()

        repository.markUsed(FirstRunTip.ADD_PLACE)
        repository.dismiss(FirstRunTip.OFFLINE_MAPS)
        runCurrent()

        assertThat(repository.state.value.currentRecordingTip).isEqualTo(FirstRunTip.PLACES_NEARBY)
        assertThat(repository.state.value.isDue(FirstRunTip.OFFLINE_MAPS)).isFalse()
    }

    private class InMemoryFirstRunTipsStore(
        private val failReads: Boolean = false,
        private val failWrites: Boolean = false
    ) : FirstRunTipsStore {
        var snapshot: FirstRunTipsStorageSnapshot = FirstRunTipsStorageSnapshot()
        var readCalls: Int = 0
        var writeCalls: Int = 0

        override suspend fun readSnapshot(): FirstRunTipsStorageSnapshot {
            readCalls += 1
            if (failReads) throw IOException("Simulated read failure")
            return snapshot
        }

        override suspend fun retireTips(tips: Set<FirstRunTip>): FirstRunTipsStorageSnapshot {
            writeCalls += 1
            if (failWrites) throw IOException("Simulated write failure")
            snapshot = snapshot.copy(
                retiredTipIds = snapshot.retiredTipIds + tips.map { it.stableId }
            )
            return snapshot
        }

        override suspend fun markNewHiker(retireTip: FirstRunTip?): FirstRunTipsStorageSnapshot {
            writeCalls += 1
            if (failWrites) throw IOException("Simulated write failure")
            val nextIds = if (retireTip != null) {
                snapshot.retiredTipIds + retireTip.stableId
            } else {
                snapshot.retiredTipIds
            }
            snapshot = snapshot.copy(retiredTipIds = nextIds, isNewHiker = true)
            return snapshot
        }
    }
}
