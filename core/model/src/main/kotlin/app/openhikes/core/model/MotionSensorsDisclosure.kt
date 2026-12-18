package app.openhikes.core.model

/**
 * The in-app explanation a hiker reads before OpenHikes may read the phone's step counter, by
 * version, and what agreeing to each lets OpenHikes do with the counts.
 *
 * The explanation is what the hiker agrees to when they choose Continue, so a use it did not name
 * needs their agreement to one that does. Continue records the version shown
 * ([UserSettings.motionDisclosureAcceptedVersion]); nothing else does. Version 1 named Auto-Pause
 * alone and was never recorded. Version 2 also names telling which of two paths the hiker took
 * where GPS dropped out, the distance evidence a recording reads at Stop. Auto-Pause reads the
 * counter on Android's permission, as under version 1; distance evidence also needs version 2, so
 * a hiker who allowed the sensors under version 1 has their counts used for Auto-Pause only until
 * they agree to the explanation again (the Motion Sensors row in Settings shows it).
 */
object MotionSensorsDisclosure {
    /** The version the app shows now. */
    const val CURRENT_VERSION = 2

    /** The first version that names telling two paths apart across a GPS gap. */
    const val GAP_PATHS_VERSION = 2

    /** Whether a hiker who agreed to [acceptedVersion] agreed to their counts telling paths apart. */
    fun allowsGapPaths(acceptedVersion: Int): Boolean = acceptedVersion >= GAP_PATHS_VERSION

    /** Whether a hiker who agreed to [acceptedVersion] has yet to read the explanation as it is now. */
    fun isOutdated(acceptedVersion: Int): Boolean = acceptedVersion < CURRENT_VERSION
}
