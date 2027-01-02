package app.openhikes.wear.record

import androidx.annotation.StringRes
import app.openhikes.wear.R

/**
 * The walk's clock as a screen draws it: [activeMillisAtAnchor] of time hiking at
 * [anchorEpochMillis], counting on from there while [isRunning]. Both it and the time it is read at
 * are the hike clock's ([app.openhikes.core.common.HikeClock]).
 */
data class WatchWalkClock(val activeMillisAtAnchor: Long, val anchorEpochMillis: Long, val isRunning: Boolean) {
    fun activeMillisAt(nowEpochMillis: Long): Long = if (isRunning) {
        activeMillisAtAnchor + (nowEpochMillis - anchorEpochMillis).coerceAtLeast(0L)
    } else {
        activeMillisAtAnchor
    }
}

/** Why Start or Continue did nothing. */
enum class WatchStartRefusal {
    /** The phone is recording a hike: a phone recording outranks one on the watch. */
    PHONE_RECORDING,

    /** The watch is still asking the phone whether it records. */
    CHECKING_PHONE,

    /** Precise location is not allowed. */
    NEEDS_LOCATION,

    /** Location is off in the watch's settings. */
    LOCATION_OFF,

    /** The journal could not be started or carried on: the watch's storage is full. */
    STORAGE,

    /** Android would not run the service that keeps a walk recording with the screen off. */
    SERVICE
}

/** How a Stop ended. */
sealed interface WatchStopOutcome {
    /** On the watch's disk, waiting for the phone or already sent. */
    data class Kept(val walkId: String, val distanceMeters: Double) : WatchStopOutcome

    /** Too short to keep: nothing was saved, and the journal is gone. */
    data object TooShort : WatchStopOutcome
}

/**
 * The hike this watch records on its own, as every surface on the watch draws it, in meters: the unit
 * is [WatchDistanceUnitSource]'s.
 */
sealed interface WatchRecordingState {
    /** The journal has not been read yet this run. */
    data object Loading : WatchRecordingState

    /**
     * Nothing recording. [refusal] says why the last Start did nothing, until the next;
     * [isStarting] while a Start waits to hear whether the phone records.
     */
    data class Idle(val refusal: WatchStartRefusal? = null, val isStarting: Boolean = false) : WatchRecordingState

    /** Recording, or paused. */
    data class Active(
        val walkId: String,
        val clock: WatchWalkClock,
        val distanceMeters: Double,
        val trailName: String?,
        val hasFix: Boolean,
        /** [app.openhikes.core.model.WatchRecordingSession.climbMeters]: `null` while the watch cannot say. */
        val climbMeters: Double? = null,
        /** [app.openhikes.core.model.WatchRecordingSession.averageSpeedMps]: `null` while no ground is covered. */
        val averageSpeedMps: Double? = null,
        /**
         * Paused by itself, since the hiker stopped: it resumes when they walk on. `false` in every
         * other pause, which only Resume ends.
         */
        val isAutoPaused: Boolean = false,
        /** Paused because the service that records with the screen off was lost: Resume retries. */
        val serviceRefused: Boolean = false,
        /**
         * Paused because the watch's location feed ended, as when Location is switched off: Resume
         * retries from the foreground.
         */
        val locationUnavailable: Boolean = false,
        /**
         * The watch's storage is full. While recording, fixes since are not written, so not counted;
         * while paused, the pause waits to be written, or a Resume could not be.
         */
        val storageFull: Boolean = false,
        /** Each Resume deserves an answer, even when the obstacle stays the same. */
        val resumeAttempt: Long = 0L
    ) : WatchRecordingState {
        val isPaused: Boolean
            get() = !clock.isRunning

        /** Whether it records, is paused, or paused itself, in the words every surface says it in. */
        @get:StringRes
        val title: Int
            get() = when {
                isAutoPaused -> R.string.watch_auto_paused_title
                isPaused -> R.string.watch_paused_title
                else -> R.string.watch_recording_title
            }

        /**
         * Paused for a reason only the app can settle or explain: Resume must ask for location, there
         * is no storage to resume on, or the service is gone, which Android starts again only from the
         * app on screen. The tile opens the app rather than offer Resume.
         */
        val resumesInApp: Boolean
            get() = isPaused && (locationUnavailable || storageFull || serviceRefused)
    }

    /**
     * A walk whose process died while it recorded, read back from its journal: carry it on, save
     * it as it stood at [stoppedAtEpochMillis], or discard it. [isStarting] while it waits to hear
     * whether the phone records, to go on. [mayCarryOnByItself] while the recording service may still
     * carry it on without the hiker ([WatchRecorder.carryOnAfterRestart]).
     */
    data class Interrupted(
        val distanceMeters: Double,
        val stoppedAtEpochMillis: Long,
        val refusal: WatchStartRefusal? = null,
        val discardFailed: Boolean = false,
        val isStarting: Boolean = false,
        val mayCarryOnByItself: Boolean = false
    ) : WatchRecordingState

    /**
     * A journal is on disk but cannot be read: Start waits until it is read or discarded.
     * [mayBeSettled] when the disk failed while the journal, or the walks kept for the phone, were
     * read: then the journal may hold no walk, or one already kept, so no notification says that a
     * hike waits, unless the recording service held one ([WatchRecorder.carryOnAfterRestart]).
     */
    data class Unreadable(val discardFailed: Boolean = false, val mayBeSettled: Boolean = false) :
        WatchRecordingState

    /** Stopped: kept, or too short. */
    data class Stopped(val outcome: WatchStopOutcome) : WatchRecordingState

    /**
     * Stopped, but the walk could not be written (the watch's storage is full). Its journal is
     * kept, so nothing is lost until the hiker discards it.
     */
    data class Unsaved(val distanceMeters: Double, val discardFailed: Boolean = false) : WatchRecordingState
}

/**
 * Whether the recording service must stay in the foreground: a walk recording or paused, or a
 * Start, Continue, or restart that still waits to hear from the phone.
 */
val WatchRecordingState.needsService: Boolean
    get() = this is WatchRecordingState.Active ||
        (this is WatchRecordingState.Idle && isStarting) ||
        (this is WatchRecordingState.Interrupted && isStarting)
