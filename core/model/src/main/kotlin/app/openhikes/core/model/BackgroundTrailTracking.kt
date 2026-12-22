package app.openhikes.core.model

/**
 * How much location access OpenHikes holds, as *Background Trail Tracking* reads it.
 *
 * Android grants location in two steps, the second only from its Settings app: access while the
 * app is in use, then *Allow all the time*. Either can be precise or approximate, and the hiker can
 * lower or withdraw either at any time without OpenHikes being asked.
 */
enum class BackgroundLocationAccess {
    /** No location access at all. */
    NONE,

    /** Location only while OpenHikes is in use, precise or approximate. */
    WHILE_IN_USE,

    /** Location all the time, but only approximate: a fix kilometers wide cannot place a trailhead. */
    ALL_THE_TIME_APPROXIMATE,

    /** Precise location all the time: the one grant under which an arrival can be noticed. */
    ALL_THE_TIME;

    val canWatch: Boolean
        get() = this == ALL_THE_TIME
}

/**
 * The trail *Background Trail Tracking* is armed for: the one whose arrival starts a walk.
 *
 * Device-local, like `HikeLocalState`: it says which trail the hiker means to walk next and keeps a
 * simplified copy of its line, so it lives in no-backup storage and never leaves the phone. The
 * line is kept rather than read from the library on every background fix because most fixes are
 * nowhere near the trail, and those cost a comparison against a few hundred points instead of a
 * whole hike read from the database.
 *
 * @property routeRevision the line the fence was drawn from, as `TrailWalkRecord.routeRevision`
 *   names it, so an edited route is noticed before a walk starts on the line it replaced.
 * @property seenAway whether a fix has placed the hiker away from the trail since it was armed, or
 *   since the last arrival. Only then can being at the line be an arrival: a trail armed while the
 *   hiker stands on it (the hike a recording just saved, a walked trail reopened at the car park, a
 *   trailhead beside home) is where they already are, not where they arrived. One flag, never a
 *   position: nothing says where the hiker was.
 */
data class ArmedTrail(
    val hikeId: HikeId,
    val title: String,
    val routeRevision: String,
    val fence: TrailArrivalFence,
    val armedAtEpochMillis: Long,
    val seenAway: Boolean = false
) {
    companion object {
        /**
         * The arming for [hike], or `null` when it cannot be armed: a recording in progress, a trail
         * with *Follow This Trail* off, or one with no line to arrive at.
         */
        fun of(hike: Hike, nowEpochMillis: Long): ArmedTrail? {
            val fence = if (hike.isRecording || !hike.autoFollowEnabled) null else TrailArrivalFence.of(hike.route)
            return fence?.let {
                ArmedTrail(
                    hikeId = hike.id,
                    title = hike.displayTitle,
                    routeRevision = TrailWalkRecord.routeRevision(hike.route),
                    fence = it,
                    armedAtEpochMillis = nowEpochMillis
                )
            }
        }
    }
}

/**
 * What *Background Trail Tracking* says under its switch in Settings, from most to least in the
 * way. The access warnings come first because without them nothing runs at all.
 */
enum class BackgroundTrailTrackingStatus {
    /** The switch is off. */
    OFF,

    /** On, but location is not allowed all the time: nothing can be noticed with the app closed. */
    NEEDS_LOCATION_ALL_THE_TIME,

    /** On and allowed all the time, but only approximately. */
    NEEDS_PRECISE_LOCATION,

    /**
     * On and allowed, but OpenHikes may not show notifications: a walk started with the app closed
     * would run unseen, so nothing is watched for.
     */
    NEEDS_NOTIFICATIONS,

    /**
     * On and allowed, but the hiker restricted OpenHikes's battery use, under which Android may
     * deliver no location and refuse to start the walk while the app is closed.
     */
    BATTERY_RESTRICTED,

    /** On and allowed, with no trail armed yet: opening one with *Follow This Trail* on arms it. */
    WAITING_FOR_TRAIL,

    /** On, allowed, and armed: the phone is watching for the hiker to arrive. */
    WATCHING
}

/**
 * What else Android has to allow, beyond location, for a walk started with OpenHikes closed to be
 * seen and to start.
 *
 * @property notifications OpenHikes may post notifications and the channels a walk and its arrival
 *   notice use are not blocked. Without them a walk's foreground notification is hidden from the
 *   notification drawer, and a walk nobody can see must never start by itself.
 * @property batteryUnrestricted the hiker has not restricted OpenHikes's battery use. Restricted,
 *   Android may deliver no location in the background and refuse the foreground service; nothing
 *   is stopped for it, but Settings says so rather than claiming to watch.
 * @property safetyAlerts the channel of the alerts for leaving the trail and finishing after dark
 *   is not blocked. A walk is seen and starts without them, so only Settings says when they are off.
 */
data class BackgroundAllowances(
    val notifications: Boolean,
    val batteryUnrestricted: Boolean,
    val safetyAlerts: Boolean = true
) {
    companion object {
        val ALL = BackgroundAllowances(notifications = true, batteryUnrestricted = true)
    }
}

/**
 * The state *Background Trail Tracking* is in, as values: the hiker's switch, the access Android
 * grants, and the armed trail. Every change is a function returning the next state, so the rules
 * for when a trail is armed, kept, or forgotten live here and nowhere else.
 *
 * ## Which trail
 *
 * The trail the hiker last opened with *Follow This Trail* on, the same trail whose screen would
 * start a walk while the app is open. It stays armed when the screen closes, since closing the app
 * closes the screen too, until another trail is opened, its *Follow This Trail* is turned off, it
 * is deleted, a walk along it begins, or the switch goes off.
 *
 * ## One arming, one walk
 *
 * A walk starting along the armed trail, however it starts, spends the arming ([spentHikeId]): a
 * hiker who has walked a trail near home must not find a second walk starting every time they
 * pass it. A screen still open on that trail does not arm it again; opening it afresh does.
 *
 * ## Arrived, not already there
 *
 * Being at the line counts only once the hiker has been seen away from it ([ArmedTrail.seenAway]):
 * a trail is armed afresh as not seen away, and every arrival makes it not seen away again, so a
 * hiker parked beside the trail sets off at most one bounded confirmation until they have left.
 *
 * @property allowances read from Android with [access]; [BackgroundAllowances.ALL] until then.
 */
data class TrailArming(
    val isSwitchOn: Boolean = false,
    val access: BackgroundLocationAccess = BackgroundLocationAccess.NONE,
    val armed: ArmedTrail? = null,
    val spentHikeId: HikeId? = null,
    val allowances: BackgroundAllowances = BackgroundAllowances.ALL
) {
    /** Whether Android lets a walk start, and be seen, with OpenHikes closed. */
    val canWatch: Boolean
        get() = access.canWatch && allowances.notifications

    /** Whether the phone should be asked to deliver location while OpenHikes is closed. */
    val watches: Boolean
        get() = isSwitchOn && canWatch && armed != null

    val status: BackgroundTrailTrackingStatus
        get() = when {
            !isSwitchOn -> BackgroundTrailTrackingStatus.OFF
            access == BackgroundLocationAccess.ALL_THE_TIME_APPROXIMATE ->
                BackgroundTrailTrackingStatus.NEEDS_PRECISE_LOCATION
            !access.canWatch -> BackgroundTrailTrackingStatus.NEEDS_LOCATION_ALL_THE_TIME
            !allowances.notifications -> BackgroundTrailTrackingStatus.NEEDS_NOTIFICATIONS
            !allowances.batteryUnrestricted -> BackgroundTrailTrackingStatus.BATTERY_RESTRICTED
            armed == null -> BackgroundTrailTrackingStatus.WAITING_FOR_TRAIL
            else -> BackgroundTrailTrackingStatus.WATCHING
        }

    /** Turning the switch off forgets the armed trail, so nothing is left behind it. */
    fun switched(on: Boolean): TrailArming = when {
        on == isSwitchOn -> this
        on -> copy(isSwitchOn = true)
        else -> TrailArming(access = access)
    }

    fun withAccess(access: BackgroundLocationAccess, allowances: BackgroundAllowances = this.allowances): TrailArming =
        copy(access = access, allowances = allowances)

    /** A fix placed the hiker away from the armed trail: the next time they are at it, they arrived. */
    fun seenAway(): TrailArming = armed?.takeUnless { it.seenAway }?.let { copy(armed = it.copy(seenAway = true)) }
        ?: this

    /**
     * An arrival set off a confirmation: until the hiker is seen away again, being at the line is
     * no arrival, whether the confirmation starts a walk or gives up.
     */
    fun arrived(): TrailArming = armed?.takeIf { it.seenAway }?.let { copy(armed = it.copy(seenAway = false)) }
        ?: this

    /**
     * The hiker opened [hike]'s screen, afresh when [freshVisit], or the open screen's hike changed.
     * With the switch on, a trail that can be armed replaces the armed one; the same trail keeps its
     * arming, fenced again if its line changed. A trail that cannot be armed leaves another armed
     * trail alone, but stands its own arming down: *Follow This Trail* turned off.
     */
    fun opened(hike: Hike, nowEpochMillis: Long, freshVisit: Boolean = true): TrailArming {
        if (!isSwitchOn || (!freshVisit && hike.id == spentHikeId)) return this
        val base = if (freshVisit && hike.id == spentHikeId) copy(spentHikeId = null) else this
        return when {
            base.armed?.hikeId == hike.id -> base.armedHikeChanged(hike.id, hike, nowEpochMillis)
            else -> ArmedTrail.of(hike, nowEpochMillis)?.let { base.copy(armed = it) } ?: base
        }
    }

    /**
     * The armed trail changed in the library: [hike] as it is now, or `null` once it is deleted.
     * A deleted trail, or one whose *Follow This Trail* went off, is forgotten; an edited line is
     * fenced again; a new title is carried along. The line is only simplified again when it changed.
     */
    fun armedHikeChanged(hikeId: HikeId, hike: Hike?, nowEpochMillis: Long): TrailArming {
        val current = armed?.takeIf { it.hikeId == hikeId } ?: return this
        return when {
            hike == null || hike.isRecording || !hike.autoFollowEnabled -> copy(armed = null)
            TrailWalkRecord.routeRevision(hike.route) != current.routeRevision ->
                copy(armed = ArmedTrail.of(hike, nowEpochMillis)?.copy(seenAway = current.seenAway))
            hike.displayTitle != current.title -> copy(armed = current.copy(title = hike.displayTitle))
            else -> this
        }
    }

    /** A walk began along [hikeId]: the arming for it is spent. */
    fun walkStarted(hikeId: HikeId): TrailArming = if (armed?.hikeId == hikeId) stoodDown() else this

    /** The arrival decision said the arming is over: forgotten, and not armed again by a screen still open. */
    fun stoodDown(): TrailArming = copy(armed = null, spentHikeId = armed?.hikeId ?: spentHikeId)
}

/**
 * Where the armed trail is kept on this phone, out of backups and device transfers. Reads and
 * writes are main-safe; a failed write keeps what was there.
 */
interface ArmedTrailStore {
    suspend fun read(): ArmedTrail?

    /** Saves [armed], or forgets the armed trail when it is `null`. Returns whether it was written. */
    suspend fun write(armed: ArmedTrail?): Boolean
}

/**
 * The phone's own delivery of location while OpenHikes is closed, the seam *Background Trail
 * Tracking* arms. Deliveries arrive through the platform and are judged by
 * [TrailArrivalDecision]; this only starts and stops them.
 */
interface TrailArrivalWatch {
    /** Asks for deliveries, replacing any earlier request. Returns `false` when the phone refused. */
    fun watch(): Boolean

    /** Stops deliveries. Safe to call when none were asked for. */
    fun stopWatching()
}

/** Reads the location access Android grants right now. */
fun interface BackgroundLocationAccessSource {
    fun current(): BackgroundLocationAccess
}

/** Reads what Android allows besides location ([BackgroundAllowances]) right now. */
fun interface BackgroundAllowancesSource {
    fun current(): BackgroundAllowances
}
