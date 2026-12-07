package app.openhikes.core.model

/**
 * Ordered queues ensuring a screen never shows two first-run tips at once.
 *
 * A later tip waits until every earlier tip in its queue has been closed or retired by using the
 * control it describes. [FirstRunTip.OFFLINE_MAPS] is the sole tip on Map Modes and therefore
 * belongs to no queue.
 */
enum class FirstRunTipQueue {
    MAIN,
    RECORDING,
    MAKER;

    val tips: List<FirstRunTip>
        get() = when (this) {
            MAIN -> listOf(
                FirstRunTip.RECORD_HIKE,
                FirstRunTip.MAKE_TRAIL,
                FirstRunTip.COMMUNITY_TAB,
                FirstRunTip.SEARCH_THIS_AREA
            )
            RECORDING -> listOf(
                FirstRunTip.ADD_PLACE,
                FirstRunTip.PLACES_NEARBY
            )
            MAKER -> listOf(
                FirstRunTip.MAKER_MAP_STOPS,
                FirstRunTip.MAKER_ROUTE_CHOICE
            )
        }
}

/**
 * The nine first-run onboarding tips across the map shell, Community, Recording, Trail Maker,
 * and Map Modes.
 *
 * Every [stableId] is pinned as a storage contract in device-local DataStore so refactoring enum
 * or class names never re-shows a tip the hiker has already dismissed or used.
 */
enum class FirstRunTip(val stableId: String, val queue: FirstRunTipQueue?) {
    RECORD_HIKE(stableId = "record-hike", queue = FirstRunTipQueue.MAIN),
    MAKE_TRAIL(stableId = "make-trail", queue = FirstRunTipQueue.MAIN),
    COMMUNITY_TAB(stableId = "community-tab", queue = FirstRunTipQueue.MAIN),
    SEARCH_THIS_AREA(stableId = "search-this-area", queue = FirstRunTipQueue.MAIN),
    ADD_PLACE(stableId = "recording-add-place", queue = FirstRunTipQueue.RECORDING),
    PLACES_NEARBY(stableId = "recording-places-nearby", queue = FirstRunTipQueue.RECORDING),
    OFFLINE_MAPS(stableId = "map-modes-offline-maps", queue = null),
    MAKER_MAP_STOPS(stableId = "maker-map-stops", queue = FirstRunTipQueue.MAKER),
    MAKER_ROUTE_CHOICE(stableId = "maker-route-choice", queue = FirstRunTipQueue.MAKER);

    companion object {
        private val byStableId: Map<String, FirstRunTip> = entries.associateBy { it.stableId }

        fun fromStableId(id: String): FirstRunTip? = byStableId[id]
    }
}

/**
 * Determines whether this app launch enables first-run tips and which backing store to use.
 *
 * UI test launches disable tips by default so existing test journeys and screenshots run
 * unchanged; tests opting into tips via `ui_test_tips` receive an isolated empty store. A launch
 * whose backing store failed to open disables tips so an empty fallback is never mistaken for a
 * first launch.
 */
enum class TipLaunch {
    FRESH,
    LIVE,
    OFF;

    companion object {
        fun resolve(isUiTesting: Boolean, showsTips: Boolean, storeFailed: Boolean): TipLaunch = when {
            storeFailed -> OFF
            isUiTesting -> if (showsTips) FRESH else OFF
            else -> LIVE
        }
    }
}

/**
 * Device-local persisted snapshot of retired first-run tip IDs and new-hiker audience status.
 */
data class FirstRunTipsStorageSnapshot(val retiredTipIds: Set<String> = emptySet(), val isNewHiker: Boolean = false) {
    val retiredTips: Set<FirstRunTip>
        get() = retiredTipIds.mapNotNull(FirstRunTip::fromStableId).toSet()
}

/**
 * Immutable reactive state of all first-run tip queues and creation-tip audience eligibility.
 */
data class FirstRunTipsState(
    val isEnabled: Boolean = false,
    val retiredTips: Set<FirstRunTip> = emptySet(),
    val audience: CreationTipsAudience = CreationTipsAudience()
) {
    val currentMainTip: FirstRunTip?
        get() = currentTipFor(FirstRunTipQueue.MAIN)

    val currentRecordingTip: FirstRunTip?
        get() = currentTipFor(FirstRunTipQueue.RECORDING)

    val currentMakerTip: FirstRunTip?
        get() = currentTipFor(FirstRunTipQueue.MAKER)

    fun currentTipFor(queue: FirstRunTipQueue): FirstRunTip? {
        if (!isEnabled) return null
        return queue.tips.firstOrNull { tip -> tip !in retiredTips }
    }

    fun isDue(tip: FirstRunTip): Boolean {
        if (!isEnabled) return false
        val queue = tip.queue
        return if (queue == null) {
            tip !in retiredTips
        } else {
            currentTipFor(queue) == tip
        }
    }

    companion object {
        val Disabled = FirstRunTipsState(isEnabled = false)
    }
}
