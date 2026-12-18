package app.openhikes.core.data

import app.openhikes.core.common.billing.ProOfferSelection
import app.openhikes.core.common.billing.StoreAnswer
import app.openhikes.core.common.billing.StoreLaunch
import app.openhikes.core.common.billing.StorePurchase
import app.openhikes.core.common.billing.StorePurchaseState
import app.openhikes.core.common.billing.StorePurchaseUpdate
import app.openhikes.core.common.billing.SubscriptionStore
import app.openhikes.core.datastore.ProEntitlementMemoryStore
import app.openhikes.core.model.ProEntitlement
import app.openhikes.core.model.ProOfferState
import app.openhikes.core.model.ProPurchaseState
import app.openhikes.core.model.ProRestoreOutcome
import app.openhikes.core.model.ProStatus
import app.openhikes.core.model.ProStoreAvailability
import app.openhikes.core.model.ProSubscription
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
 *   unreachable Play changes nothing. No Google Play at all is a "no".
 * - Only the "no" is remembered across launches ([ProEntitlementMemoryStore]); a "yes" is asked
 *   for again each launch, and until it comes [ProEntitlement.UNKNOWN] lets a chosen style draw.
 *
 * There is no server: purchases are taken as Play's client reports them, as iOS takes StoreKit's.
 * What is at stake is a per-view map bill, and a server holding a hiker's account is not something
 * OpenHikes keeps.
 */
internal class DefaultProEntitlementRepository(
    private val store: SubscriptionStore,
    private val memory: ProEntitlementMemoryStore,
    private val scope: CoroutineScope,
    packageName: String
) : ProEntitlementRepository {
    private val state = MutableStateFlow(ProStatus())
    private val memoryRead = MutableStateFlow(false)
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
            val remembersNo = try {
                memory.remembersNotEntitled()
            } catch (_: IOException) {
                false
            }
            if (remembersNo) {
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
            StoreLaunch.LAUNCHED -> Unit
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
            StoreAnswer.Unavailable -> applyNoGooglePlay(ticket)
            // Play could not be reached: nothing is known, so nothing changes.
            StoreAnswer.Failed -> Unit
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

    private suspend fun applyNoGooglePlay(ticket: Long) {
        answerLock.withLock {
            if (ticket < appliedTicket) return@withLock
            appliedTicket = ticket
            state.update { current ->
                current.copy(
                    entitlement = ProEntitlement.NOT_ENTITLED,
                    store = ProStoreAvailability.UNAVAILABLE,
                    isPending = false,
                    isOnHold = false,
                    purchase = ProPurchaseState.IDLE
                )
            }
            rememberQuietly(isEntitled = false)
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
            memory.remember(isEntitled)
        } catch (_: IOException) {
            // Forgetting costs one launch of "unknown" at most; the next answer is remembered.
        }
    }
}
