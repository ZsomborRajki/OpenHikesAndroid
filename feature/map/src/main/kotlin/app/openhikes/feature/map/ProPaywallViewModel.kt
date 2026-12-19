package app.openhikes.feature.map

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.data.ProEntitlementRepository
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.MapStyle
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.ProEntitlement
import app.openhikes.core.model.ProOffer
import app.openhikes.core.model.ProOfferState
import app.openhikes.core.model.ProPurchaseState
import app.openhikes.core.model.ProRestoreOutcome
import app.openhikes.core.model.ProStatus
import app.openhikes.core.model.ProStoreAvailability
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Everything the OpenHikes Pro paywall shows.
 *
 * [proStyles] is what Pro unlocks in this build, which is exactly what the map gates: the paywall
 * lists everything it sells and sells nothing it does not list. [restoreOutcome] is the last
 * restore's answer until the hiker has read it.
 */
@Immutable
data class ProPaywallUiState(
    val proStyles: List<MapStyle>,
    val status: ProStatus = ProStatus(),
    val isRestoring: Boolean = false,
    val restoreOutcome: ProRestoreOutcome? = null
) {
    /** A listed map is billed per view by its provider, so the paywall says what Pro pays for. */
    val showsKeepsOpenStreetMapFree: Boolean
        get() = proStyles.any { it.requiresApiKey }

    val offer: ProOffer?
        get() = status.offer

    val isSubscribed: Boolean
        get() = status.entitlement == ProEntitlement.ENTITLED

    val canSubscribe: Boolean
        get() = status.store == ProStoreAvailability.AVAILABLE &&
            status.offer != null &&
            status.purchase != ProPurchaseState.IN_PROGRESS &&
            !status.isPending &&
            !status.isOnHold &&
            !isSubscribed

    /**
     * A subscription on hold is still this account's: Play would answer Subscribe with "already
     * owned" and nothing would happen. The hiker fixes the payment in Google Play instead, so the
     * paywall offers that and no Subscribe at all.
     */
    val showsSubscribe: Boolean
        get() = !status.isOnHold

    val canRestore: Boolean
        get() = status.store != ProStoreAvailability.UNAVAILABLE && !isRestoring

    val isLoadingOffer: Boolean
        get() = status.offer == null &&
            status.offerState == ProOfferState.LOADING &&
            status.store != ProStoreAvailability.UNAVAILABLE

    /** The one message the paywall shows, if any, most pressing first. */
    val message: ProPaywallMessage?
        get() = when {
            status.store == ProStoreAvailability.UNAVAILABLE -> ProPaywallMessage.NO_GOOGLE_PLAY
            status.isOnHold -> ProPaywallMessage.ON_HOLD
            status.isPending -> ProPaywallMessage.PENDING
            status.purchase == ProPurchaseState.FAILED -> ProPaywallMessage.PURCHASE_FAILED
            restoreOutcome == ProRestoreOutcome.FAILED -> ProPaywallMessage.RESTORE_FAILED
            status.offer == null && status.offerState == ProOfferState.MISSING -> ProPaywallMessage.NOT_FOR_SALE
            status.offer == null && status.offerState == ProOfferState.FAILED -> ProPaywallMessage.STORE_UNREACHABLE
            else -> null
        }
}

/** What the paywall has to tell the hiker beyond its offer. */
enum class ProPaywallMessage {
    NO_GOOGLE_PLAY,
    ON_HOLD,
    PENDING,
    PURCHASE_FAILED,
    RESTORE_FAILED,
    NOT_FOR_SALE,
    STORE_UNREACHABLE
}

/**
 * Drives the OpenHikes Pro paywall: asks Google Play afresh when it opens (prices and free-trial
 * eligibility can change), and buys or restores through [ProEntitlementRepository].
 */
@HiltViewModel
class ProPaywallViewModel @Inject constructor(
    private val proEntitlementRepository: ProEntitlementRepository,
    mapProviderKeys: MapProviderKeys
) : ViewModel() {
    private val proStyles = MapStyleCatalog.proStyles(mapProviderKeys)
    private val restoreState = MutableStateFlow(RestoreState())

    val manageSubscriptionUrl: String = proEntitlementRepository.manageSubscriptionUrl

    val uiState: StateFlow<ProPaywallUiState> = combine(
        proEntitlementRepository.status,
        restoreState
    ) { status, restore ->
        ProPaywallUiState(
            proStyles = proStyles,
            status = status,
            isRestoring = restore.isRestoring,
            restoreOutcome = restore.outcome
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = ProPaywallUiState(proStyles = proStyles, status = proEntitlementRepository.status.value)
    )

    init {
        proEntitlementRepository.refresh()
    }

    fun onSubscribe() {
        restoreState.update { it.copy(outcome = null) }
        viewModelScope.launch { proEntitlementRepository.purchase() }
    }

    fun onRestore() {
        if (restoreState.value.isRestoring) return
        proEntitlementRepository.dismissPurchaseFailure()
        restoreState.value = RestoreState(isRestoring = true)
        viewModelScope.launch {
            val outcome = proEntitlementRepository.restore()
            restoreState.value = RestoreState(outcome = outcome)
        }
    }

    fun onTryAgain() {
        proEntitlementRepository.dismissPurchaseFailure()
        restoreState.update { it.copy(outcome = null) }
        proEntitlementRepository.refresh()
    }

    fun onDismissRestoreOutcome() {
        restoreState.update { it.copy(outcome = null) }
    }

    private data class RestoreState(val isRestoring: Boolean = false, val outcome: ProRestoreOutcome? = null)

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
