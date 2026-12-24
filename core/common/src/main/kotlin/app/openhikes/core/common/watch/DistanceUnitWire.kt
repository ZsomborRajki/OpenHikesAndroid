package app.openhikes.core.common.watch

import app.openhikes.core.model.DistanceUnit

internal const val UNIT_METRIC = "metric"
private const val UNIT_IMPERIAL = "imperial"

/** The unit as every payload of the phone-to-watch link spells it. */
internal fun DistanceUnit.toWire(): String = when (this) {
    DistanceUnit.METRIC -> UNIT_METRIC
    DistanceUnit.IMPERIAL -> UNIT_IMPERIAL
}

/** The unit [wire] spells, or `null` for one this app does not know. */
internal fun distanceUnitFromWire(wire: String): DistanceUnit? = when (wire) {
    UNIT_METRIC -> DistanceUnit.METRIC
    UNIT_IMPERIAL -> DistanceUnit.IMPERIAL
    else -> null
}
