package app.openhikes.core.data

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.billing.ProOfferSelection
import app.openhikes.core.common.billing.StoreAnswer
import app.openhikes.core.common.billing.StoreLaunch
import app.openhikes.core.common.billing.StorePurchase
import app.openhikes.core.common.billing.StorePurchaseState
import app.openhikes.core.common.billing.StorePurchaseUpdate
import app.openhikes.core.common.billing.SubscriptionStore
import app.openhikes.core.datastore.ProEntitlementMemoryStore
import app.openhikes.core.datastore.RememberedProAnswer
import app.openhikes.core.model.ProEntitlement
import app.openhikes.core.model.ProOfferState
import app.openhikes.core.model.ProPurchaseState
import app.openhikes.core.model.ProRestoreOutcome
import app.openhikes.core.model.ProStatus
import app.openhikes.core.model.ProStoreAvailability
import app.openhikes.core.model.ProSubscription
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * OpenHikes Pro: whether this Google Account holds it, what Google Play would sell, and buying and
 * restoring it. Main-safe.
 */
interface ProEntitlementRepository {
    /**
     * The gate every map style passes through (see `MapStyleCatalog.renderable`). It emits only once
     * the remembered answer has been read, so a hiker Play last said "no" to never draws a billed
     * tile while Play is asked again; then every change.
     */
    val entitlement: Flow<ProEntitlement>

    /** Everything the paywall and Settings show. */
    val status: StateFlow<ProStatus>

    /** Google Play's page for managing or cancelling the subscription. */
    val manageSubscriptionUrl: String

    /** Asks Google Play again what this account owns and what it would sell. On every foreground. */
    fun refresh()

    /** Opens Google Play's purchase sheet for the offer [status] describes; its outcome lands there. */
    suspend fun purchase()

    /** Asks Google Play what this account owns, and says what that turned out to be. */
    suspend fun restore(): ProRestoreOutcome

    /** Clears [ProPurchaseState.FAILED] once the hiker has read it. */
    fun dismissPurchaseFailure()
}

/**
 * [ProEntitlementRepository] over the [SubscriptionStore] seam, following Google Play Billing's
 * documented flow:
 *
 * - Only a `PURCHASED` purchase that Play does not hold back grants Pro. A held-back one (account
 *   hold after a failed renewal, or a pause) does not, and the paywall says how to fix it; a
 *   cancelled subscription keeps Pro until its period ends, because Play keeps returning it until
 *   then, and a grace period keeps it too.
 * - Every refresh acknowledges a granted purchase not yet acknowledged, so one whose first attempt
 *   failed is retried on the next foreground, well inside Play's three days.
 * - A `PENDING` purchase grants nothing; Pro unlocks when Play reports it purchased.
 * - Answers are ordered: one asked for earlier never replaces one asked for later, and an
 *   unreachable Play changes nothing.
 * - Play's last real answer is remembered across launches ([ProEntitlementMemoryStore]): after a
 *   "no" a launch starts locked; otherwise it starts [ProEntitlement.UNKNOWN], which lets a chosen
 *   style draw for the moment Play takes to answer, so a subscriber's map does not flick locked.
 * - A check that gets no answer never holds that window open. A Play that cannot bill now (no Play
 *   Store, no account, an outdated or blocked one) locks Pro while nothing is known this run. So
 *   does a failed check (Play unreachable, a hung or broken connection), unless Play said "yes"
 *   within [UNANSWERED_GRACE_MILLIS]: a subscriber whose Play falters keeps Pro for that long, and a
 *   lapsed one whose Play never answers again gets no more than that. Neither is remembered, and
 *   Play's next real answer replaces it. (Play answers from its own cache with no network, so being
 *   offline is not a failure: Play's cached answer is the one used.)
 * - A purchase sheet always ends: Play's answer that names no Pro purchase, a restore, or
 *   [PURCHASE_OUTCOME_TIMEOUT_MILLIS] without any answer returns the paywall to Subscribe.
 *
 * There is no server: purchases are taken as Play's client reports them, as iOS takes StoreKit's.
 * What is at stake is a per-view map bill, and a server holding a hiker's account is not something
 * OpenHikes keeps.
 */
internal class DefaultProEntitlementRepository(
    private val store: SubscriptionStore,
    private val memory: ProEntitlementMemoryStore,
    private val scope: CoroutineScope,
    private val clock: OpenHikesClock,
    packageName: String
) : ProEntitlementRepository {
    private val state = MutableStateFlow(ProStatus())
    private val memoryRead = MutableStateFlow(false)
    private val remembered = CompletableDeferred<RememberedProAnswer>()
    private val answerLock = Mutex()
    private val issuedTickets = AtomicLong(0L)
    private var appliedTicket = 0L

    override val status: StateFlow<ProStatus> = state.asStateFlow()

    override val entitlement: Flow<ProEntitlement> = combine(memoryRead, state) { isRead, current ->
        current.entitlement.takeIf { isRead }
    }.filterNotNull().distinctUntilChanged()

    override val manageSubscriptionUrl: String = ProSubscription.manageUrl(packageName)

    init {
        scope.launch {
            val answer = try {
                memory.lastAnswer()
            } catch (_: IOException) {
                RememberedProAnswer.None
            }
            remembered.complete(answer)
            if (answer == RememberedProAnswer.NotEntitled) {
                state.update { current ->
                    if (current.entitlement == ProEntitlement.UNKNOWN) {
                        current.copy(entitlement = ProEntitlement.NOT_ENTITLED)
                    } else {
                        current
                    }
                }
            }
            memoryRead.value = true
        }
        scope.launch {
            store.purchaseUpdates.collect(::onPurchaseUpdate)
        }
    }

    override fun refresh() {
        scope.launch {
            readOwned()
            loadOffer()
        }
    }

    override suspend fun purchase() {
        val current = state.value
        val offer = current.offer ?: return
        if (current.purchase == ProPurchaseState.IN_PROGRESS) return
        state.update { it.copy(purchase = ProPurchaseState.IN_PROGRESS) }
        when (store.launchPurchase(ProSubscription.PRODUCT_ID, offer.offerToken)) {
            StoreLaunch.LAUNCHED -> scope.launch { endPurchaseLeftOpen() }
            StoreLaunch.ALREADY_OWNED -> {
                state.update { it.copy(purchase = ProPurchaseState.IDLE) }
                readOwned()
            }
            StoreLaunch.UNAVAILABLE -> state.update {
                it.copy(purchase = ProPurchaseState.IDLE, store = ProStoreAvailability.UNAVAILABLE)
            }
            StoreLaunch.FAILED -> state.update { it.copy(purchase = ProPurchaseState.FAILED) }
        }
    }

    override suspend fun restore(): ProRestoreOutcome = when (readOwned()) {
        is StoreAnswer.Answered -> {
            // The hiker is back on the paywall asking: whatever sheet was open has closed.
            endPurchaseInProgress()
            val now = state.value
            when {
                now.entitlement == ProEntitlement.ENTITLED -> ProRestoreOutcome.RESTORED
                now.isPending || now.isOnHold -> ProRestoreOutcome.HELD_BACK
                else -> ProRestoreOutcome.NOTHING_TO_RESTORE
            }
        }
        StoreAnswer.Unavailable, StoreAnswer.Failed -> ProRestoreOutcome.FAILED
    }

    override fun dismissPurchaseFailure() {
        state.update { current ->
            if (current.purchase == ProPurchaseState.FAILED) current.copy(purchase = ProPurchaseState.IDLE) else current
        }
    }

    private suspend fun readOwned(): StoreAnswer<List<StorePurchase>> {
        val ticket = issuedTickets.incrementAndGet()
        val answer = store.ownedSubscriptions()
        when (answer) {
            is StoreAnswer.Answered -> applyOwned(ticket, answer.value)
            StoreAnswer.Unavailable -> applyCannotBill(ticket)
            StoreAnswer.Failed -> applyUnanswered(ticket)
        }
        return answer
    }

    private suspend fun applyOwned(ticket: Long, purchases: List<StorePurchase>) {
        val pro = purchases.filter { ProSubscription.PRODUCT_ID in it.productIds }
        val granted = pro.filter { it.state == StorePurchaseState.PURCHASED && !it.isSuspended }
        val isEntitled = granted.isNotEmpty()
        val applied = answerLock.withLock {
            if (ticket < appliedTicket) return@withLock false
            appliedTicket = ticket
            state.update { current ->
                current.copy(
                    entitlement = if (isEntitled) ProEntitlement.ENTITLED else ProEntitlement.NOT_ENTITLED,
                    store = ProStoreAvailability.AVAILABLE,
                    isPending = pro.any { it.state == StorePurchaseState.PENDING },
                    isOnHold = pro.any { it.isSuspended },
                    purchase = if (isEntitled) ProPurchaseState.IDLE else current.purchase
                )
            }
            rememberQuietly(isEntitled)
            true
        }
        if (applied) acknowledgeUnacknowledged(granted)
    }

    /**
     * Google Play cannot bill on this device now. That is not Play saying this account holds no Pro,
     * so it is never remembered: it locks Pro for this run only where nothing better is known (a
     * style chosen earlier stops drawing billed tiles nobody may be paying for), and an answer Play
     * already gave this run stands. The next answer Play gives replaces it.
     */
    private suspend fun applyCannotBill(ticket: Long) {
        answerLock.withLock {
            if (ticket < appliedTicket) return@withLock
            state.update { current ->
                current.copy(
                    entitlement = if (current.entitlement == ProEntitlement.UNKNOWN) {
                        ProEntitlement.NOT_ENTITLED
                    } else {
                        current.entitlement
                    },
                    store = ProStoreAvailability.UNAVAILABLE,
                    purchase = ProPurchaseState.IDLE
                )
            }
        }
    }

    /**
     * Play could not be reached, or did not answer. That says nothing about the account, so an
     * answer Play already gave this run stands and nothing is remembered. While nothing is known,
     * only a "yes" Play gave within [UNANSWERED_GRACE_MILLIS] keeps a Pro style drawing; otherwise
     * Pro locks for this run, so a Play that never answers cannot hold the unknown window open.
     */
    private suspend fun applyUnanswered(ticket: Long) {
        val keepsWaiting = when (val last = remembered.await()) {
            is RememberedProAnswer.Entitled ->
                clock.nowEpochMillis() - last.answeredAtEpochMillis in 0..UNANSWERED_GRACE_MILLIS
            RememberedProAnswer.NotEntitled, RememberedProAnswer.None -> false
        }
        if (keepsWaiting) return
        answerLock.withLock {
            if (ticket < appliedTicket) return@withLock
            state.update { current ->
                if (current.entitlement == ProEntitlement.UNKNOWN) {
                    current.copy(entitlement = ProEntitlement.NOT_ENTITLED)
                } else {
                    current
                }
            }
        }
    }

    /** Play answered without granting or holding back Pro: a sheet still marked open has ended. */
    private fun endPurchaseInProgress() {
        state.update { current ->
            if (current.purchase ==
                ProPurchaseState.IN_PROGRESS
            ) {
                current.copy(purchase = ProPurchaseState.IDLE)
            } else {
                current
            }
        }
    }

    /**
     * Play reports every purchase sheet's end through its listener, but a sheet whose answer never
     * comes (the app was in the background when it did, or Play dropped it) must not leave Subscribe
     * disabled for the life of the process: after [PURCHASE_OUTCOME_TIMEOUT_MILLIS] the paywall
     * returns to Subscribe and what the account owns is read again, so a purchase that did go
     * through still unlocks Pro.
     */
    private suspend fun endPurchaseLeftOpen() {
        val ended = withTimeoutOrNull(PURCHASE_OUTCOME_TIMEOUT_MILLIS) {
            state.first { it.purchase != ProPurchaseState.IN_PROGRESS }
        }
        if (ended == null) {
            endPurchaseInProgress()
            readOwned()
        }
    }

    private suspend fun loadOffer() {
        when (val answer = store.subscriptionOffers(ProSubscription.PRODUCT_ID)) {
            is StoreAnswer.Answered -> {
                val offer = ProOfferSelection.select(answer.value)
                state.update { current ->
                    current.copy(
                        offer = offer,
                        offerState = if (offer != null) ProOfferState.READY else ProOfferState.MISSING,
                        store = ProStoreAvailability.AVAILABLE
                    )
                }
            }
            StoreAnswer.Unavailable -> state.update { current ->
                current.copy(offer = null, offerState = ProOfferState.MISSING, store = ProStoreAvailability.UNAVAILABLE)
            }
            StoreAnswer.Failed -> state.update { current ->
                if (current.offer != null) current else current.copy(offerState = ProOfferState.FAILED)
            }
        }
    }

    private suspend fun onPurchaseUpdate(update: StorePurchaseUpdate) {
        when (update) {
            is StorePurchaseUpdate.Purchases -> {
                val pro = update.purchases.filter { ProSubscription.PRODUCT_ID in it.productIds }
                if (pro.any { it.state == StorePurchaseState.PURCHASED && !it.isSuspended }) {
                    applyOwned(issuedTickets.incrementAndGet(), update.purchases)
                } else if (pro.any { it.state == StorePurchaseState.PENDING }) {
                    state.update { it.copy(isPending = true, purchase = ProPurchaseState.IDLE) }
                } else {
                    // Play closed the sheet with an answer that names no Pro purchase (an empty or
                    // missing list): nothing was bought, so the sheet is over.
                    endPurchaseInProgress()
                }
                // The update names only what changed; the whole answer comes from Play's query.
                readOwned()
            }
            StorePurchaseUpdate.Cancelled -> state.update { it.copy(purchase = ProPurchaseState.IDLE) }
            StorePurchaseUpdate.AlreadyOwned -> {
                state.update { it.copy(purchase = ProPurchaseState.IDLE) }
                readOwned()
            }
            StorePurchaseUpdate.Unavailable -> state.update {
                it.copy(purchase = ProPurchaseState.IDLE, store = ProStoreAvailability.UNAVAILABLE)
            }
            StorePurchaseUpdate.Failed -> state.update { it.copy(purchase = ProPurchaseState.FAILED) }
        }
    }

    private suspend fun acknowledgeUnacknowledged(granted: List<StorePurchase>) {
        for (purchase in granted) {
            if (!purchase.isAcknowledged) store.acknowledge(purchase.purchaseToken)
        }
    }

    private suspend fun rememberQuietly(isEntitled: Boolean) {
        try {
            memory.remember(isEntitled, clock.nowEpochMillis())
        } catch (_: IOException) {
            // Forgetting costs one launch of "unknown" at most; the next answer is remembered.
        }
    }

    internal companion object {
        /** How long a purchase sheet may stay open with no answer from Play before the paywall resets. */
        const val PURCHASE_OUTCOME_TIMEOUT_MILLIS = 10 * 60 * 1_000L

        /**
         * How long after Play's last "yes" a launch whose check gets no answer keeps drawing Pro
         * styles: enough to ride out a Play Store that falters for a day or two, short enough that
         * a lapsed subscriber whose Play never answers again does not keep billed maps for free.
         */
        const val UNANSWERED_GRACE_MILLIS = 3 * 24 * 60 * 60 * 1_000L
    }
}
