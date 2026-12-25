package app.openhikes.core.model

import java.net.URI
import java.net.URISyntaxException
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

/**
 * The id of a hike shared as an `openhikes.app` link: exactly 22 characters of `[0-9A-Za-z]`,
 * the record name the iOS app draws from a cryptographic source, or what this app works out from
 * a link's [HikeLinkKey].
 *
 * The id is the only thing that keeps a link private, and the only thing a request carries, so
 * nothing else is ever looked up: [parse] refuses anything of another shape before it can reach
 * a URL, and the constructor is private so no other path makes one.
 */
@JvmInline
value class SharedHikeLinkId private constructor(val value: String) {
    /** The link itself, as it is handed out. */
    val url: String
        get() = "https://$HOST/$value"

    override fun toString(): String = value

    companion object {
        const val LENGTH = 22

        /** The site a link names, and the only host it is fetched from. */
        const val HOST = "openhikes.app"

        /**
         * The longest address [fromLink] reads. A shared hike's address is 44 characters; the
         * rest leaves room for a query a messenger adds, and nothing longer is parsed at all.
         */
        const val MAX_LINK_LENGTH = 2_048

        /** [text] as an id, or `null` for anything that is not exactly one. */
        fun parse(text: String?): SharedHikeLinkId? =
            text?.takeIf { it.length == LENGTH && it.all(::isIdSymbol) }?.let(::SharedHikeLinkId)

        /**
         * The id in a shared hike's address, `https://openhikes.app/<id>`, or `null` for any
         * other address: another scheme or host, a port, user info, a deeper path (the web
         * editor at `/<id>/edit` included), or a path that is not an id. The single trailing
         * slash the site itself redirects away is accepted; a query or fragment is ignored, as
         * the site ignores one. An address longer than [MAX_LINK_LENGTH] is not read.
         */
        fun fromLink(link: String?): SharedHikeLinkId? {
            val uri = link?.takeIf { it.length <= MAX_LINK_LENGTH }?.let(::parseUri) ?: return null
            val isSiteAddress = uri.scheme.equals("https", ignoreCase = true) &&
                uri.rawUserInfo == null &&
                uri.port == -1 &&
                uri.host?.lowercase(Locale.ROOT) == HOST
            val path = uri.rawPath.orEmpty()
            val segment = path.removePrefix("/").removeSuffix("/")
            return if (isSiteAddress && path.startsWith("/")) parse(segment) else null
        }

        private fun parseUri(text: String): URI? = try {
            URI(text)
        } catch (_: URISyntaxException) {
            null
        }

        private fun isIdSymbol(symbol: Char): Boolean = symbol in '0'..'9' || symbol in 'A'..'Z' || symbol in 'a'..'z'
    }
}

/** Whether a shared line carries times (a walk) or not (a trail drawn or imported without them). */
enum class SharedHikeKind {
    WALK,
    TRAIL
}

/**
 * The sender's own figures for a shared hike's whole line, each `null` where the document has
 * none. They are shown as sent rather than worked out again from the line, which the sender may
 * have thinned to fit the document.
 */
data class SharedHikeFigures(
    val distanceMeters: Double? = null,
    val ascentMeters: Double? = null,
    val descentMeters: Double? = null,
    val highestMeters: Double? = null,
    val lowestMeters: Double? = null,
    val durationSeconds: Double? = null,
    val movingSeconds: Double? = null,
    val estimatedSeconds: Double? = null
)

/**
 * One place of a shared hike. [kind] is the sender's word for it, kept as sent; [symbol] is the
 * place symbol it names, or `null` for a word this app draws as a plain pin.
 */
data class SharedHikePlace(val coordinate: GeoCoordinate, val name: String, val kind: String, val note: String?) {
    val symbol: TrailPlaceSymbol?
        get() = TrailPlaceSymbol.entries.firstOrNull { it.rawValue.equals(kind, ignoreCase = true) }
}

/**
 * A hike someone shared as a link, read from its "openhikes.share" version 1 document.
 *
 * [route] holds the line as the document draws it: heights where it has them, and a
 * [RouteBoundary.PAUSED] point at each break, so a pause stays a gap and is never walked. It
 * carries no times: the document gives seconds since the first point ([secondsFromStart]) and a
 * calendar [day] without a time of day, on purpose, and nothing here makes one up.
 */
data class SharedHike(
    val title: String,
    val day: LocalDate,
    val kind: SharedHikeKind,
    val recorded: Boolean,
    val sharedBy: String?,
    val notes: String?,
    val tintHex: String,
    val route: List<RouteCoordinate>,
    val secondsFromStart: List<Long>?,
    val figures: SharedHikeFigures,
    val places: List<SharedHikePlace>
) {
    /**
     * The instant a saved copy is dated with: noon of [day] where the phone is, which reads as
     * that day for anyone within twelve hours of this zone. The copy shows a day only, and its
     * line keeps no times: the document leaves the time of day out on purpose, and a line timed
     * from a made-up hour would claim one in a GPX file, place the hiker's own photos of that
     * hour on it, and count someone else's walk in their Totals.
     */
    fun savedDateEpochMillis(zoneId: ZoneId): Long =
        day.atTime(LocalTime.NOON).atZone(zoneId).toInstant().toEpochMilli()
}

/**
 * What became of asking for a shared hike. Every failure is an answer the screen can word,
 * never an exception.
 */
sealed interface SharedHikeLoad {
    data class Loaded(val hike: SharedHike) : SharedHikeLoad

    /** No hike has this link: never had, or its sender stopped sharing it. */
    data object NotFound : SharedHikeLoad

    /** There is a document, but not one this app can read. */
    data object Unreadable : SharedHikeLoad

    /** The document is a later version of the format, written by a newer app. */
    data object NewerVersion : SharedHikeLoad

    /** Nothing was sent: the phone has no connection. */
    data object Offline : SharedHikeLoad

    /** Nothing was sent: Data Saver holds back requests on this metered connection. */
    data object DataSaver : SharedHikeLoad

    /** The request went out and no usable answer came back; trying again may work. */
    data object Unavailable : SharedHikeLoad
}

/** Fetches the document behind a shared hike's link. */
fun interface SharedHikeLinkSource {
    suspend fun load(id: SharedHikeLinkId): SharedHikeLoad
}

/** What asking to add a shared hike to My Hikes came to. */
sealed interface SharedHikeAddOutcome {
    data class Added(val hikeId: HikeId) : SharedHikeAddOutcome

    /** Nothing was written: a copy of this link's hike is already in My Hikes, as [hikeId]. */
    data class AlreadyInMyHikes(val hikeId: HikeId) : SharedHikeAddOutcome

    data object Failed : SharedHikeAddOutcome
}

/**
 * How a shared hike's first copy in My Hikes is known again: its [HikeId] is made from the link's
 * id, so opening the same link twice finds the copy without a table of its own, and a second copy
 * the hiker asks for takes a random id like any other hike. Deleting the copy frees the id.
 *
 * The id is a name-based UUID of the link's id. It stays on this device and in the hiker's own
 * backups; it is never sent, and nobody can work the link back out of it.
 */
object SharedHikeCopies {
    private const val NAMESPACE = "openhikes.share/"

    fun firstCopyId(id: SharedHikeLinkId): HikeId =
        HikeId(java.util.UUID.nameUUIDFromBytes((NAMESPACE + id.value).toByteArray(Charsets.UTF_8)).toString())
}
