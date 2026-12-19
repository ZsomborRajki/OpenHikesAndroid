package app.openhikes.core.model

/**
 * Whether this device's Google Play account holds OpenHikes Pro, as far as the app knows.
 *
 * Three answers rather than a `Boolean`, as on iOS. [UNKNOWN] is the window before Google Play has
 * answered on a device that has never been told "no": the map keeps drawing a Pro style chosen
 * earlier, so a subscriber's map does not flash to the free one at every launch, while Map Modes
 * waits rather than offering to sell or select one. Only the negative answer is remembered across
 * launches, so a lapsed or never-subscribed hiker starts at [NOT_ENTITLED] and no billed tile is
 * requested while Play is still being asked.
 */
enum class ProEntitlement {
    ENTITLED,
    NOT_ENTITLED,
    UNKNOWN;

    /** Whether the map may draw [style]: a free style always, a Pro one unless the answer is "no". */
    fun allows(style: MapStyle): Boolean = !style.requiresPro || this != NOT_ENTITLED

    /** What a tap on [style]'s card in Map Modes does. */
    fun tapAction(style: MapStyle): MapStyleTapAction = when {
        !style.requiresPro || this == ENTITLED -> MapStyleTapAction.SELECT
        this == NOT_ENTITLED -> MapStyleTapAction.UNLOCK
        else -> MapStyleTapAction.WAIT
    }
}

/** What a tap on a style card does, given the entitlement. */
enum class MapStyleTapAction {
    /** The style is chosen. */
    SELECT,

    /** The style is locked: the tap opens the OpenHikes Pro paywall. */
    UNLOCK,

    /** Google Play has not answered yet: the card is disabled until it does. */
    WAIT
}
