package app.openhikes.core.data

import app.cash.turbine.test
import app.openhikes.core.common.billing.StoreAnswer
import app.openhikes.core.common.billing.StoreLaunch
import app.openhikes.core.common.billing.StorePurchaseState
import app.openhikes.core.common.billing.StorePurchaseUpdate
import app.openhikes.core.datastore.ProEntitlementMemoryStore
import app.openhikes.core.datastore.RememberedProAnswer
import app.openhikes.core.model.ProEntitlement
import app.openhikes.core.model.ProOfferState
import app.openhikes.core.model.ProPurchaseState
import app.openhikes.core.model.ProRestoreOutcome
import app.openhikes.core.model.ProStoreAvailability
import app.openhikes.core.model.ProSubscription
import app.openhikes.core.testing.FakeSubscriptionStore
import app.openhikes.core.testing.FakeSubscriptionStore.Companion.proPurchase
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProEntitlementRepositoryTest {
    private val store = FakeSubscriptionStore()
    private val clock = TestClock()
    private val memory = InMemoryProEntitlementMemory()

    // The repository works in the background scope, which advanceUntilIdle leaves alone.
    private fun TestScope.settle() {
        advanceUntilIdle()
        runCurrent()
    }

    private fun TestScope.repository(scope: CoroutineScope = backgroundScope) = DefaultProEntitlementRepository(
        store = store,
        memory = memory,
        scope = scope,
        clock = clock,
        packageName = "app.openhikes"
    )

    @Test
    fun firstLaunchIsUnknownUntilPlayAnswers() = runTest {
        val repository = repository()

        repository.entitlement.test {
            assertThat(awaitItem()).isEqualTo(ProEntitlement.UNKNOWN)
            store.ownsPro()
            repository.refresh()
            assertThat(awaitItem()).isEqualTo(ProEntitlement.ENTITLED)
        }
    }

    @Test
    fun playsLastAnswerIsRememberedAcrossProcessDeath() = runTest {
        repository().apply {
            refresh()
            settle()
        }
        assertThat(memory.remembersNo).isTrue()

        // A new process, before Play has answered: starts locked, so no billed tile is asked for.
        val relaunched = repository()
        assertThat(relaunched.entitlement.first()).isEqualTo(ProEntitlement.NOT_ENTITLED)

        store.ownsPro()
        relaunched.refresh()
        settle()
        assertThat(memory.answer).isEqualTo(RememberedProAnswer.Entitled(clock.nowEpochMillis()))

        // A "yes" never unlocks a launch by itself: the next process asks again and waits as "unknown".
        val subscriberRelaunch = repository()
        assertThat(subscriberRelaunch.entitlement.first()).isEqualTo(ProEntitlement.UNKNOWN)
    }

    @Test
    fun theGateWaitsForTheRememberedAnswer() = runTest {
        memory.remembersNo = true
        memory.holdReads = true
        val repository = repository()
        settle()

        repository.entitlement.test {
            expectNoEvents()
            memory.releaseReads()
            assertThat(awaitItem()).isEqualTo(ProEntitlement.NOT_ENTITLED)
        }
    }

    @Test
    fun lapseLocksAndReturnUnlocks() = runTest {
        store.ownsPro()
        val repository = repository()
        repository.refresh()
        settle()
        assertThat(repository.status.value.entitlement).isEqualTo(ProEntitlement.ENTITLED)

        store.ownsNothing()
        repository.refresh()
        settle()
        assertThat(repository.status.value.entitlement).isEqualTo(ProEntitlement.NOT_ENTITLED)
        assertThat(memory.remembersNo).isTrue()

        store.ownsPro()
        repository.refresh()
        settle()
        assertThat(repository.status.value.entitlement).isEqualTo(ProEntitlement.ENTITLED)
    }

    @Test
    fun accountHoldIsNotEntitledAndSaysSo() = runTest {
        store.owned = StoreAnswer.Answered(listOf(proPurchase(isSuspended = true)))
        val repository = repository()

        repository.refresh()
        settle()

        val status = repository.status.value
        assertThat(status.entitlement).isEqualTo(ProEntitlement.NOT_ENTITLED)
        assertThat(status.isOnHold).isTrue()
        assertThat(store.acknowledged).isEmpty()
    }

    @Test
    fun withoutGooglePlayProIsLockedAndTheStoreUnavailable() = runTest {
        store.removeGooglePlay()
        val repository = repository()

        repository.refresh()
        settle()

        val status = repository.status.value
        assertThat(status.entitlement).isEqualTo(ProEntitlement.NOT_ENTITLED)
        assertThat(status.store).isEqualTo(ProStoreAvailability.UNAVAILABLE)
        assertThat(status.offer).isNull()
        // Not Play's answer about this account, so never remembered: it is asked again next launch.
        assertThat(memory.remembersNo).isFalse()
        assertThat(repository.restore()).isEqualTo(ProRestoreOutcome.FAILED)
    }

    @Test
    fun aPlayThatCannotBillAndThenAnswersTakesTheAnswer() = runTest {
        // Cannot bill first: locked for this run only, nothing remembered.
        store.removeGooglePlay()
        val repository = repository()
        repository.refresh()
        settle()
        assertThat(repository.status.value.entitlement).isEqualTo(ProEntitlement.NOT_ENTITLED)
        assertThat(memory.remembersNo).isFalse()
        assertThat(repository().entitlement.first()).isEqualTo(ProEntitlement.UNKNOWN)

        // Then Play answers "yes": the subscriber's map unlocks.
        store.ownsPro()
        store.offers = StoreAnswer.Answered(listOf(FakeSubscriptionStore.MONTHLY_BASE_PLAN))
        repository.refresh()
        settle()
        assertThat(repository.status.value.entitlement).isEqualTo(ProEntitlement.ENTITLED)
        assertThat(repository.status.value.store).isEqualTo(ProStoreAvailability.AVAILABLE)
        assertThat(memory.remembersNo).isFalse()

        // And when Play's own answer is "no", that is remembered.
        store.ownsNothing()
        repository.refresh()
        settle()
        assertThat(repository.status.value.entitlement).isEqualTo(ProEntitlement.NOT_ENTITLED)
        assertThat(memory.remembersNo).isTrue()
    }

    @Test
    fun aPlayThatCannotBillAfterAnAnswerKeepsTheAnswer() = runTest {
        store.ownsPro()
        val subscriber = repository()
        subscriber.refresh()
        settle()

        store.removeGooglePlay()
        subscriber.refresh()
        settle()
        store.owned = StoreAnswer.Failed
        subscriber.refresh()
        settle()

        assertThat(subscriber.status.value.entitlement).isEqualTo(ProEntitlement.ENTITLED)
        assertThat(memory.remembersNo).isFalse()

        // A real "no", then a Play that cannot bill: still "no", and still remembered as Play said.
        store.ownsNothing()
        store.offers = StoreAnswer.Answered(listOf(FakeSubscriptionStore.MONTHLY_BASE_PLAN))
        subscriber.refresh()
        settle()
        store.removeGooglePlay()
        subscriber.refresh()
        settle()

        assertThat(subscriber.status.value.entitlement).isEqualTo(ProEntitlement.NOT_ENTITLED)
        assertThat(memory.remembersNo).isTrue()
    }

    @Test
    fun aTransientFailureIsNeverRememberedAsNo() = runTest {
        store.owned = StoreAnswer.Failed
        val repository = repository()
        repository.refresh()
        settle()

        // Nothing known and no answer: locked for this run, but not remembered as Play's "no".
        assertThat(repository.status.value.entitlement).isEqualTo(ProEntitlement.NOT_ENTITLED)
        assertThat(memory.answer).isEqualTo(RememberedProAnswer.None)

        store.ownsNothing()
        repository.refresh()
        settle()
        assertThat(repository.status.value.entitlement).isEqualTo(ProEntitlement.NOT_ENTITLED)
        assertThat(memory.remembersNo).isTrue()
    }

    @Test
    fun aPlayThatNeverAnswersCannotHoldTheUnknownWindowOpen() = runTest {
        // A lapsed subscriber: Play's last answer was "yes", longer ago than the grace.
        store.ownsPro()
        repository().apply {
            refresh()
            settle()
        }
        clock.advanceBy(Duration.ofMillis(DefaultProEntitlementRepository.UNANSWERED_GRACE_MILLIS + 1))

        // Play now fails every check, launch after launch: each launch locks once the check fails.
        store.owned = StoreAnswer.Failed
        repeat(2) {
            val relaunched = repository()
            assertThat(relaunched.entitlement.first()).isEqualTo(ProEntitlement.UNKNOWN)
            relaunched.refresh()
            settle()
            assertThat(relaunched.status.value.entitlement).isEqualTo(ProEntitlement.NOT_ENTITLED)
        }
    }

    @Test
    fun aSubscriberWhosePlayFaltersKeepsProWithinTheGrace() = runTest {
        store.ownsPro()
        repository().apply {
            refresh()
            settle()
        }
        clock.advanceBy(Duration.ofHours(30))

        store.owned = StoreAnswer.Failed
        val relaunched = repository()
        relaunched.refresh()
        settle()
        assertThat(relaunched.entitlement.first()).isEqualTo(ProEntitlement.UNKNOWN)

        // Play comes back with its real answer, which replaces the wait either way.
        store.ownsNothing()
        relaunched.refresh()
        settle()
        assertThat(relaunched.status.value.entitlement).isEqualTo(ProEntitlement.NOT_ENTITLED)
    }

    @Test
    fun aClockSetBackBeforePlaysLastYesGetsNoGrace() = runTest {
        store.ownsPro()
        repository().apply {
            refresh()
            settle()
        }
        clock.advanceBy(Duration.ofDays(-1))

        store.owned = StoreAnswer.Failed
        val relaunched = repository()
        relaunched.refresh()
        settle()
        assertThat(relaunched.status.value.entitlement).isEqualTo(ProEntitlement.NOT_ENTITLED)
    }

    @Test
    fun anUnreachablePlayChangesNothing() = runTest {
        store.ownsPro()
        val repository = repository()
        repository.refresh()
        settle()

        store.owned = StoreAnswer.Failed
        store.offers = StoreAnswer.Failed
        repository.refresh()
        settle()

        assertThat(repository.status.value.entitlement).isEqualTo(ProEntitlement.ENTITLED)
        assertThat(repository.status.value.offerState).isEqualTo(ProOfferState.READY)
        assertThat(memory.remembersNo).isFalse()
    }

    @Test
    fun anOlderAnswerNeverReplacesANewerOne() = runTest {
        val repository = repository()
        val older = store.holdNextOwnedQuery()
        val newer = store.holdNextOwnedQuery()
        repository.refresh()
        repository.refresh()
        settle()

        newer.complete(StoreAnswer.Answered(listOf(proPurchase())))
        settle()
        older.complete(StoreAnswer.Answered(emptyList()))
        settle()

        assertThat(repository.status.value.entitlement).isEqualTo(ProEntitlement.ENTITLED)
    }

    @Test
    fun aPendingPurchaseGrantsNothingUntilPlayCompletesIt() = runTest {
        val repository = repository()
        repository.refresh()
        settle()

        repository.purchase()
        assertThat(store.launches).containsExactly(FakeSubscriptionStore.MONTHLY_OFFER_TOKEN)
        assertThat(repository.status.value.purchase).isEqualTo(ProPurchaseState.IN_PROGRESS)

        val pending = proPurchase(state = StorePurchaseState.PENDING, isAcknowledged = false)
        store.owned = StoreAnswer.Answered(listOf(pending))
        store.deliver(StorePurchaseUpdate.Purchases(listOf(pending)))
        settle()
        assertThat(repository.status.value.entitlement).isEqualTo(ProEntitlement.NOT_ENTITLED)
        assertThat(repository.status.value.isPending).isTrue()
        assertThat(repository.status.value.purchase).isEqualTo(ProPurchaseState.IDLE)
        assertThat(store.acknowledged).isEmpty()

        val completed = proPurchase(isAcknowledged = false)
        store.owned = StoreAnswer.Answered(listOf(completed))
        store.deliver(StorePurchaseUpdate.Purchases(listOf(completed)))
        settle()
        assertThat(repository.status.value.entitlement).isEqualTo(ProEntitlement.ENTITLED)
        assertThat(repository.status.value.isPending).isFalse()
        assertThat(store.acknowledged).contains(FakeSubscriptionStore.PRO_PURCHASE_TOKEN)
    }

    @Test
    fun anUnacknowledgedPurchaseIsAcknowledgedOnTheNextRefresh() = runTest {
        store.ownsPro(acknowledged = false)
        store.acknowledgesPurchases = false
        val repository = repository()
        repository.refresh()
        settle()
        assertThat(repository.status.value.entitlement).isEqualTo(ProEntitlement.ENTITLED)
        assertThat(store.acknowledged).isEmpty()

        store.acknowledgesPurchases = true
        repository.refresh()
        settle()

        assertThat(store.acknowledged).containsExactly(FakeSubscriptionStore.PRO_PURCHASE_TOKEN)
    }

    @Test
    fun aFailedPurchaseIsShownUntilDismissed() = runTest {
        val repository = repository()
        repository.refresh()
        settle()
        repository.purchase()

        store.deliver(StorePurchaseUpdate.Failed)
        settle()
        assertThat(repository.status.value.purchase).isEqualTo(ProPurchaseState.FAILED)

        repository.dismissPurchaseFailure()
        assertThat(repository.status.value.purchase).isEqualTo(ProPurchaseState.IDLE)
    }

    @Test
    fun aCancelledPurchaseSheetChangesNothing() = runTest {
        val repository = repository()
        repository.refresh()
        settle()
        repository.purchase()

        store.deliver(StorePurchaseUpdate.Cancelled)
        settle()

        assertThat(repository.status.value.purchase).isEqualTo(ProPurchaseState.IDLE)
        assertThat(repository.status.value.entitlement).isEqualTo(ProEntitlement.NOT_ENTITLED)
    }

    @Test
    fun aSheetPlayClosesWithoutAProPurchaseEnds() = runTest {
        val repository = repository()
        repository.refresh()
        settle()
        repository.purchase()
        assertThat(repository.status.value.purchase).isEqualTo(ProPurchaseState.IN_PROGRESS)

        // Play answers OK with no purchase in its list (or none for Pro).
        store.deliver(StorePurchaseUpdate.Purchases(emptyList()))
        settle()

        assertThat(repository.status.value.purchase).isEqualTo(ProPurchaseState.IDLE)
        assertThat(repository.status.value.entitlement).isEqualTo(ProEntitlement.NOT_ENTITLED)
        repository.purchase()
        assertThat(store.launches).hasSize(2)
    }

    @Test
    fun aSheetPlayNeverAnswersEndsInTime() = runTest {
        val repository = repository()
        repository.refresh()
        settle()
        repository.purchase()
        advanceTimeBy(DefaultProEntitlementRepository.PURCHASE_OUTCOME_TIMEOUT_MILLIS - 1)
        runCurrent()
        assertThat(repository.status.value.purchase).isEqualTo(ProPurchaseState.IN_PROGRESS)

        // The purchase did go through, though its answer never arrived: reading what the account
        // owns after the wait unlocks Pro.
        store.ownsPro(acknowledged = false)
        advanceTimeBy(2)
        settle()

        assertThat(repository.status.value.purchase).isEqualTo(ProPurchaseState.IDLE)
        assertThat(repository.status.value.entitlement).isEqualTo(ProEntitlement.ENTITLED)
        assertThat(store.acknowledged).containsExactly(FakeSubscriptionStore.PRO_PURCHASE_TOKEN)
    }

    @Test
    fun restoreEndsASheetLeftOpen() = runTest {
        val repository = repository()
        repository.refresh()
        settle()
        repository.purchase()

        assertThat(repository.restore()).isEqualTo(ProRestoreOutcome.NOTHING_TO_RESTORE)

        assertThat(repository.status.value.purchase).isEqualTo(ProPurchaseState.IDLE)
    }

    @Test
    fun alreadyOwnedReReadsWhatTheAccountOwns() = runTest {
        val repository = repository()
        repository.refresh()
        settle()
        store.ownsPro()
        store.launchResult = StoreLaunch.ALREADY_OWNED

        repository.purchase()
        settle()

        assertThat(repository.status.value.entitlement).isEqualTo(ProEntitlement.ENTITLED)
        assertThat(repository.status.value.purchase).isEqualTo(ProPurchaseState.IDLE)
    }

    @Test
    fun restoreSaysWhatItFound() = runTest {
        val repository = repository()
        assertThat(repository.restore()).isEqualTo(ProRestoreOutcome.NOTHING_TO_RESTORE)

        store.owned = StoreAnswer.Failed
        assertThat(repository.restore()).isEqualTo(ProRestoreOutcome.FAILED)

        store.owned = StoreAnswer.Answered(listOf(proPurchase(state = StorePurchaseState.PENDING)))
        assertThat(repository.restore()).isEqualTo(ProRestoreOutcome.HELD_BACK)

        store.ownsPro()
        assertThat(repository.restore()).isEqualTo(ProRestoreOutcome.RESTORED)
    }

    @Test
    fun theOfferIsWhatThePaywallSellsAndAFreeTrialIsPreferred() = runTest {
        store.offers = StoreAnswer.Answered(
            listOf(FakeSubscriptionStore.MONTHLY_BASE_PLAN, FakeSubscriptionStore.FREE_WEEK_TRIAL)
        )
        val repository = repository()
        repository.refresh()
        settle()

        val offer = repository.status.value.offer
        assertThat(offer?.offerToken).isEqualTo(FakeSubscriptionStore.FREE_WEEK_OFFER_TOKEN)
        assertThat(offer?.formattedPrice).isEqualTo(FakeSubscriptionStore.MONTHLY_PRICE)
        repository.purchase()
        assertThat(store.launches).containsExactly(FakeSubscriptionStore.FREE_WEEK_OFFER_TOKEN)
    }

    @Test
    fun noOfferLeavesNothingToBuy() = runTest {
        store.offers = StoreAnswer.Answered(emptyList())
        val repository = repository()
        repository.refresh()
        settle()

        assertThat(repository.status.value.offerState).isEqualTo(ProOfferState.MISSING)
        repository.purchase()
        assertThat(store.launches).isEmpty()
    }

    @Test
    fun manageLinkOpensPlaysPageForThisSubscription() = runTest {
        assertThat(repository().manageSubscriptionUrl).isEqualTo(
            "https://play.google.com/store/account/subscriptions" +
                "?sku=${ProSubscription.PRODUCT_ID}&package=app.openhikes"
        )
    }
}

/** Memory that outlives a repository, as the file does a process. */
private class InMemoryProEntitlementMemory : ProEntitlementMemoryStore {
    var answer: RememberedProAnswer = RememberedProAnswer.None
    var remembersNo: Boolean
        get() = answer == RememberedProAnswer.NotEntitled
        set(value) {
            answer = if (value) RememberedProAnswer.NotEntitled else RememberedProAnswer.None
        }
    var holdReads = false
    private val readGate = CompletableDeferred<Unit>()

    fun releaseReads() {
        readGate.complete(Unit)
    }

    override suspend fun lastAnswer(): RememberedProAnswer {
        if (holdReads) readGate.await()
        return answer
    }

    override suspend fun remember(isEntitled: Boolean, atEpochMillis: Long) {
        answer = if (isEntitled) RememberedProAnswer.Entitled(atEpochMillis) else RememberedProAnswer.NotEntitled
    }
}
