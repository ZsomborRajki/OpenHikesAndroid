package app.openhikes.core.model

/**
 * The one OpenHikes Pro subscription on Google Play.
 */
object ProSubscription {
    /**
     * The Play Console product ID. It mirrors the iOS product (`<app id>.pro.maps.monthly`) and is
     * recorded against every purchase, so it can never change without stranding every subscriber.
     * The `.maps` and `.monthly` parts stay whatever Pro comes to unlock and whatever plans join it.
     */
    const val PRODUCT_ID = "app.openhikes.pro.maps.monthly"

    /** The product's one base plan: monthly, auto-renewing. */
    const val BASE_PLAN_ID = "monthly"

    /** How often the base plan renews; an offer billed on any other period is not sold. */
    val BILLING_PERIOD = ProBillingPeriod(count = 1, unit = ProBillingPeriod.Unit.MONTH)

    private const val SUBSCRIPTIONS_URL = "https://play.google.com/store/account/subscriptions"

    /** Google Play's own page for this subscription, where it is managed or cancelled. */
    fun manageUrl(packageName: String): String = "$SUBSCRIPTIONS_URL?sku=$PRODUCT_ID&package=$packageName"
}

/**
 * A billing period as Google Play spells it (ISO 8601, such as `P1M` or `P7D`).
 */
data class ProBillingPeriod(val count: Int, val unit: Unit) {
    enum class Unit {
        DAY,
        WEEK,
        MONTH,
        YEAR
    }

    companion object {
        private val PATTERN = Regex("^P([1-9][0-9]{0,2})([DWMY])$")

        /** Parses a single-unit ISO 8601 period such as `P1W`, or `null` for anything else. */
        fun parse(iso: String): ProBillingPeriod? {
            val match = PATTERN.matchEntire(iso.trim()) ?: return null
            val unit = when (match.groupValues[2]) {
                "D" -> Unit.DAY
                "W" -> Unit.WEEK
                "M" -> Unit.MONTH
                else -> Unit.YEAR
            }
            return ProBillingPeriod(count = match.groupValues[1].toInt(), unit = unit)
        }
    }
}

/**
 * The offer the paywall describes and a tap on Subscribe buys: the same offer, always.
 *
 * [formattedPrice] is Google Play's own, in the buyer's currency and format. [freeTrial] is set only
 * when Play offers this account a free trial before the monthly price.
 */
data class ProOffer(
    val offerToken: String,
    val formattedPrice: String,
    val billingPeriod: ProBillingPeriod,
    val freeTrial: ProBillingPeriod? = null
)

/** Whether Google Play can sell anything on this device. */
enum class ProStoreAvailability {
    /** Not asked yet, or asking. */
    CHECKING,

    /** Google Play answered. */
    AVAILABLE,

    /** No Google Play, or Play cannot bill here (no account, an unsupported country, blocked). */
    UNAVAILABLE
}

/** Where loading [ProOffer] stands. */
enum class ProOfferState {
    LOADING,
    READY,

    /** Play answered but has no offer this app can describe (not set up, or not for this account). */
    MISSING,

    /** Play could not be reached this time. */
    FAILED
}

/** Where a purchase the hiker started stands. */
enum class ProPurchaseState {
    IDLE,

    /** Google Play's purchase sheet is open. */
    IN_PROGRESS,

    /** The purchase ended in an error; nothing was bought. Cleared when dismissed or retried. */
    FAILED
}

/**
 * Everything the paywall and Settings show about OpenHikes Pro.
 *
 * [isPending] is a purchase Play has taken but not completed (a slow payment method): Pro unlocks
 * when it completes. [isOnHold] is a subscription Play holds back (account hold after a failed
 * renewal, or paused): it is not entitled, and the hiker fixes it in Google Play.
 */
data class ProStatus(
    val entitlement: ProEntitlement = ProEntitlement.UNKNOWN,
    val store: ProStoreAvailability = ProStoreAvailability.CHECKING,
    val offerState: ProOfferState = ProOfferState.LOADING,
    val offer: ProOffer? = null,
    val isPending: Boolean = false,
    val isOnHold: Boolean = false,
    val purchase: ProPurchaseState = ProPurchaseState.IDLE
)

/**
 * What a tap on Restore Purchases turned out to be. Only [NOTHING_TO_RESTORE] has asked Google Play
 * and been told this account owns nothing; [FAILED] never got an answer and must not claim that.
 */
enum class ProRestoreOutcome {
    RESTORED,

    /** Play holds a purchase back (pending payment, or on hold): [ProStatus] says which. */
    HELD_BACK,
    NOTHING_TO_RESTORE,
    FAILED
}
