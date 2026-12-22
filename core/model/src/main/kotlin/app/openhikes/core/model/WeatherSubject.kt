package app.openhikes.core.model

/**
 * What the weather chip and forecast sheet are currently about.
 */
sealed interface WeatherSubject {
    val coordinate: GeoCoordinate
    val placeName: String?
    val key: String

    fun moved(to: GeoCoordinate): WeatherSubject

    /**
     * Whether this subject and [other] describe the same weather location (same cache key and
     * within [WeatherFocus.MOVEMENT_THRESHOLD_METERS]).
     */
    fun isSameWeatherLocationAs(other: WeatherSubject): Boolean = key == other.key &&
        RouteGeometry.distanceMeters(coordinate, other.coordinate) < WeatherFocus.MOVEMENT_THRESHOLD_METERS

    /**
     * Whether a reading requested for this subject describes the sky over a walk on [hikeId].
     */
    fun isAboutWalk(hikeId: HikeId, walkCoordinate: GeoCoordinate?): Boolean = when (this) {
        is Trail ->
            this.hikeId == hikeId ||
                (
                    walkCoordinate != null &&
                        RouteGeometry.distanceMeters(coordinate, walkCoordinate) <=
                        WeatherFocus.TRAIL_FOLLOW_RADIUS_METERS
                    )
        is Me ->
            walkCoordinate != null &&
                RouteGeometry.distanceMeters(coordinate, walkCoordinate) <= WeatherFocus.TRAIL_FOLLOW_RADIUS_METERS
        is Place -> false
    }

    /**
     * Wherever the hiker currently stands. Owned by an active recording while pinned.
     */
    data class Me(override val coordinate: GeoCoordinate) : WeatherSubject {
        override val placeName: String? = null
        override val key: String = KEY

        override fun moved(to: GeoCoordinate): WeatherSubject = Me(to)

        companion object {
            const val KEY = "me"
        }
    }

    /**
     * A fixed searched place or curated trailhead/preview location.
     */
    data class Place(override val coordinate: GeoCoordinate, val name: String) : WeatherSubject {
        override val placeName: String = name
        override val key: String = "place:${coordinate.latitude}:${coordinate.longitude}:$name"

        override fun moved(to: GeoCoordinate): WeatherSubject = copy(coordinate = to)
    }

    /**
     * A selected saved hike anchored at its route midpoint, following the hiker once they are
     * within [WeatherFocus.TRAIL_FOLLOW_RADIUS_METERS].
     */
    data class Trail(override val coordinate: GeoCoordinate, val hikeId: HikeId, val name: String) : WeatherSubject {
        override val placeName: String = name
        override val key: String = "trail:${hikeId.value}"

        override fun moved(to: GeoCoordinate): WeatherSubject = copy(coordinate = to)
    }

    companion object {
        /** [hike] at its route's midpoint, or `null` while it has no route. */
        fun trail(hike: Hike): Trail? = hike.route.getOrNull(hike.route.size / 2)?.let { midpoint ->
            Trail(coordinate = midpoint.coordinate, hikeId = hike.id, name = hike.title)
        }

        fun trail(hikeId: HikeId, name: String, coordinates: List<GeoCoordinate>): Trail? {
            if (coordinates.isEmpty()) return null
            return Trail(
                coordinate = coordinates[coordinates.size / 2],
                hikeId = hikeId,
                name = name
            )
        }
    }
}

/**
 * Complete visual state of the weather chip in a sheet's header.
 *
 * [Idle] is the only state that draws no chip.
 */
sealed interface WeatherBadgeState {
    val subject: WeatherSubject?
    val snapshot: WeatherSnapshot?

    data object Idle : WeatherBadgeState {
        override val subject: WeatherSubject? = null
        override val snapshot: WeatherSnapshot? = null
    }

    data class Loading(override val subject: WeatherSubject) : WeatherBadgeState {
        override val snapshot: WeatherSnapshot? = null
    }

    data class Reading(override val snapshot: WeatherSnapshot, override val subject: WeatherSubject) : WeatherBadgeState

    data class Unavailable(override val subject: WeatherSubject) : WeatherBadgeState {
        override val snapshot: WeatherSnapshot? = null
    }
}

/**
 * Refresh status for a weather forecast alongside any cached reading already on screen.
 */
enum class WeatherRefreshStatus {
    IDLE,
    REFRESHING,
    FAILED
}

/**
 * The refresh status of the badge's forecast, keyed by the [WeatherSubject.key] it describes, so a
 * reader pairing it with the badge can ignore a status that still belongs to the previous subject.
 */
data class WeatherRefreshState(
    val subjectKey: String? = null,
    val status: WeatherRefreshStatus = WeatherRefreshStatus.IDLE
) {
    /** The status for [subjectKey], or [WeatherRefreshStatus.IDLE] when this state describes another subject. */
    fun statusFor(subjectKey: String?): WeatherRefreshStatus =
        if (subjectKey != null && subjectKey == this.subjectKey) status else WeatherRefreshStatus.IDLE
}

/**
 * State emitted by an independent place forecast stream, pairing the visible [badgeState] with
 * its live [refreshStatus] so a failed refresh preserves any cached reading without hiding the
 * failure.
 */
data class PlaceForecastState(
    val badgeState: WeatherBadgeState,
    val refreshStatus: WeatherRefreshStatus = WeatherRefreshStatus.IDLE
)

/**
 * Snapshot paired with the original subject it was fetched for so moving focus never relocates
 * a cached forecast's coordinates.
 */
data class StoredWeatherReading(val snapshot: WeatherSnapshot, val subject: WeatherSubject) {
    /**
     * Where and when [snapshot]'s warnings were checked, falling back to [subject]'s coordinate
     * and [snapshot]'s capture time when [WeatherSnapshot.alertOrigin] was not set explicitly.
     */
    val effectiveAlertOrigin: WeatherAlertOrigin?
        get() = if (snapshot.alerts == null) {
            null
        } else {
            snapshot.alertOrigin ?: WeatherAlertOrigin(
                coordinate = subject.coordinate,
                checkedAtEpochMillis = snapshot.capturedAtEpochMillis
            )
        }

    /**
     * [snapshot] as it may be shown for [target]: keeps warnings (with explicit [WeatherAlertOrigin])
     * only when the warning check still covers [target]'s coordinates, and clears them to `null`
     * ("not checked") otherwise so a cached reading for another point never displays or announces
     * its warnings for [target].
     */
    fun snapshotFor(target: WeatherSubject): WeatherSnapshot {
        val origin = effectiveAlertOrigin ?: return snapshot.withoutAlerts()
        return if (origin.covers(target.coordinate)) {
            if (snapshot.alertOrigin == origin) snapshot else snapshot.copy(alertOrigin = origin)
        } else {
            snapshot.withoutAlerts()
        }
    }
}

/**
 * Reverse-geocoded city and IANA time zone for the forecast detail sheet header and clock.
 */
data class WeatherPlaceDescription(val cityName: String? = null, val timeZoneId: String? = null)

/**
 * The badge's state together with the town and time zone of the place its reading was fetched,
 * published as one value so a reader never pairs a reading with another place's town, not even for
 * the moment between two separate updates. [cityName] is `null` until that place has been looked
 * up, where it has no town, and for the hiker's own forecast, so the sheet shows the subject's own
 * title meanwhile; [timeZoneId] then falls back to the forecast payload's zone.
 */
data class PlacedWeatherBadge(
    val badgeState: WeatherBadgeState = WeatherBadgeState.Idle,
    val cityName: String? = null,
    val timeZoneId: String? = null
)

/**
 * What the town on an open forecast sheet answers: which subject the badge is about ([subjectKey],
 * which does not move with the hiker) and where the reading shown for it was fetched
 * ([readingSource], `null` until one has landed). It moves only when the answer could, so a sheet
 * looks the town up again when it moves and never per GPS fix, per clock tick, or for another
 * reading fetched where the last one was.
 */
data class WeatherPlaceQuestion(val subjectKey: String, val readingSource: WeatherSubject?)

/**
 * Pure focus precedence state machine deciding which [WeatherSubject] owns the badge.
 *
 * Active recordings hold a pin that ignores trail selection and place searches until ended;
 * stopping releases the pin while keeping the last subject on screen.
 */
data class WeatherFocusState(val subject: WeatherSubject? = null, val isPinnedToHiker: Boolean = false)

/**
 * Transitions for [WeatherFocusState] enforcing recording precedence and the 25 km trail radius.
 */
object WeatherFocus {
    const val TRAIL_FOLLOW_RADIUS_METERS = 25_000.0
    const val MOVEMENT_THRESHOLD_METERS = 500.0

    fun pinToHiker(coordinate: GeoCoordinate?): WeatherFocusState = WeatherFocusState(
        subject = coordinate?.let { WeatherSubject.Me(it) },
        isPinnedToHiker = true
    )

    fun unpinFromHiker(current: WeatherFocusState): WeatherFocusState = current.copy(isPinnedToHiker = false)

    fun focus(current: WeatherFocusState, subject: WeatherSubject): WeatherFocusState {
        if (current.isPinnedToHiker) return current
        return if (current.subject == subject) current else current.copy(subject = subject)
    }

    fun defaultToHiker(current: WeatherFocusState, coordinate: GeoCoordinate): WeatherFocusState {
        if (current.subject != null) return current
        return current.copy(subject = WeatherSubject.Me(coordinate))
    }

    /**
     * Applies hiker movement when the active subject follows the hiker (`Me` always, `Trail`
     * within [TRAIL_FOLLOW_RADIUS_METERS], `Place` never) and displacement from the active
     * weather anchor meets [minimumDisplacementMeters] (preventing stationary GPS jitter from
     * arming 60-second refreshes). When no subject is anchored yet, any fix is accepted.
     *
     * Hops each shorter than the threshold never re-anchor, so warnings checked at one point and
     * carried to a nearby anchor could keep standing for a hiker who has since walked well beyond
     * both. The subject also follows the hiker out of the area [shownWarningsCheck] covers when it
     * still covers the anchor, so those warnings read as not checked there and a (throttled)
     * movement refresh is owed.
     */
    fun hikerMoved(
        current: WeatherFocusState,
        coordinate: GeoCoordinate,
        minimumDisplacementMeters: Double = MOVEMENT_THRESHOLD_METERS,
        shownWarningsCheck: WeatherAlertOrigin? = null
    ): Pair<WeatherFocusState, Boolean> {
        val nextSubject = subjectFollowing(current, coordinate)
        val previous = current.subject
        val leftCheckedArea = previous != null &&
            shownWarningsCheck != null &&
            shownWarningsCheck.covers(previous.coordinate) &&
            !shownWarningsCheck.covers(coordinate)
        val displacedEnough = previous == null ||
            leftCheckedArea ||
            RouteGeometry.distanceMeters(previous.coordinate, coordinate) >= minimumDisplacementMeters
        return if (nextSubject == null || nextSubject == previous || !displacedEnough) {
            current to false
        } else {
            current.copy(subject = nextSubject) to true
        }
    }

    /**
     * Explicit "focus on me" action: moves to the hiker or keeps a trail they are already on,
     * returning both the updated state and the asked subject key.
     */
    fun focusOnHiker(current: WeatherFocusState, coordinate: GeoCoordinate): Pair<WeatherFocusState, String> {
        val asked = subjectFollowing(current, coordinate) ?: WeatherSubject.Me(coordinate)
        val next = if (current.subject == asked) current else current.copy(subject = asked)
        return next to asked.key
    }

    /** Whether the subject in front moves to a hiker at [coordinate]; without one, it becomes them. */
    fun followsHiker(current: WeatherFocusState, coordinate: GeoCoordinate): Boolean =
        subjectFollowing(current, coordinate) != null

    private fun subjectFollowing(current: WeatherFocusState, coordinate: GeoCoordinate): WeatherSubject? {
        val subject = current.subject
        if (current.isPinnedToHiker || subject == null) return WeatherSubject.Me(coordinate)
        return when (subject) {
            is WeatherSubject.Me -> WeatherSubject.Me(coordinate)
            is WeatherSubject.Trail -> {
                val dist = RouteGeometry.distanceMeters(subject.coordinate, coordinate)
                if (dist <= TRAIL_FOLLOW_RADIUS_METERS) subject.moved(coordinate) else null
            }
            is WeatherSubject.Place -> null
        }
    }
}
