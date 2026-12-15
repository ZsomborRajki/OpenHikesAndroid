package app.openhikes

/**
 * Ceiling for a Robolectric journey's `waitUntil`. A wait returns as soon as its condition holds, so
 * this only bounds a failure; it is generous because a cold Robolectric start on a loaded CI runner
 * can take several seconds to compose and settle a screen.
 */
internal const val JOURNEY_WAIT_MILLIS = 15_000L
