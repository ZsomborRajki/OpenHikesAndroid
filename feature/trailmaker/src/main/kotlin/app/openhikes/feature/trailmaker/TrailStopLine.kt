package app.openhikes.feature.trailmaker

import android.content.Context
import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalResources
import app.openhikes.core.common.photos.PhotoCreditNotice
import app.openhikes.core.common.photos.PhotoCreditWording
import app.openhikes.core.data.R as CoreDataR
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailStopRole
import app.openhikes.core.ui.R as CoreUiR
import app.openhikes.core.ui.components.labelRes
import app.openhikes.core.ui.format.HikeMetricsFormatter
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject

/**
 * The words a stop is described with, looked up in the app's language. A seam so the map pins the
 * view model builds and the rows and card the screen draws say a stop the same way, and so view
 * model tests run on the JVM without resources.
 */
interface TrailStopWords {
    /** *Start*, *Destination*, or *Stop 2*. */
    fun role(role: TrailStopRole): String

    /** The heading of a stop along the way that nothing names: *Point at 1,420 m*. */
    fun pointAt(elevation: String): String

    /** How far along the route a stop is: *2.4 km along the route*. */
    fun alongRoute(distance: String): String

    /** What TalkBack reads for another way between two stops: *Alternative route, 1 hour 5 minutes*. */
    fun alternativeRoute(spokenTime: String): String

    /** A kind of place a search finds, *Viewpoint*, or *Place* for one of no known kind. */
    fun placeKind(symbol: TrailPlaceSymbol?): String

    /** The words a Wikimedia Commons photo's credit is said in; see [PhotoCreditNotice]. */
    val photoCredit: PhotoCreditWording

    /** A map pin for [count] photos taken at one spot: *3 photos*. */
    fun photoCount(count: Int): String
}

internal class ResourceTrailStopWords(private val resources: Resources) : TrailStopWords {
    override fun role(role: TrailStopRole): String = when (role) {
        TrailStopRole.Start -> resources.getString(R.string.trail_stop_start)
        TrailStopRole.End -> resources.getString(R.string.trail_stop_destination)
        is TrailStopRole.Stop -> resources.getString(R.string.trail_stop_numbered, role.number)
    }

    override fun pointAt(elevation: String): String = resources.getString(R.string.trail_stop_point_at, elevation)

    override fun alongRoute(distance: String): String = resources.getString(R.string.trail_stop_along_route, distance)

    override fun alternativeRoute(spokenTime: String): String =
        resources.getString(R.string.trail_alternative_spoken, spokenTime)

    override fun placeKind(symbol: TrailPlaceSymbol?): String =
        resources.getString(symbol?.labelRes() ?: CoreUiR.string.place_unnamed_fallback)

    override val photoCredit: PhotoCreditWording = ResourcePhotoCreditWording(resources)

    override fun photoCount(count: Int): String = resources.getQuantityString(R.plurals.trail_photo_count, count, count)
}

/** A Commons photo's credit in the words the app's photo viewers and shares use. */
internal class ResourcePhotoCreditWording(private val resources: Resources) : PhotoCreditWording {
    override fun byAuthorUnderLicense(author: String, license: String): String =
        resources.getString(CoreDataR.string.photo_share_credit_by_license, author, license)

    override fun byAuthor(author: String): String = resources.getString(CoreDataR.string.photo_share_credit_by, author)

    override fun underLicense(license: String): String =
        resources.getString(CoreDataR.string.photo_share_credit_license_only, license)
}

/** The application's words, read at each call so a change of the app's language is followed. */
internal class ApplicationTrailStopWords @Inject constructor(@ApplicationContext private val context: Context) :
    TrailStopWords {
    override fun role(role: TrailStopRole): String = ResourceTrailStopWords(context.resources).role(role)

    override fun pointAt(elevation: String): String = ResourceTrailStopWords(context.resources).pointAt(elevation)

    override fun alongRoute(distance: String): String = ResourceTrailStopWords(context.resources).alongRoute(distance)

    override fun alternativeRoute(spokenTime: String): String =
        ResourceTrailStopWords(context.resources).alternativeRoute(spokenTime)

    override fun placeKind(symbol: TrailPlaceSymbol?): String =
        ResourceTrailStopWords(context.resources).placeKind(symbol)

    override val photoCredit: PhotoCreditWording
        get() = ResourcePhotoCreditWording(context.resources)

    override fun photoCount(count: Int): String = ResourceTrailStopWords(context.resources).photoCount(count)
}

@Module
@InstallIn(SingletonComponent::class)
internal interface TrailStopWordsModule {
    @Binds
    fun bindTrailStopWords(impl: ApplicationTrailStopWords): TrailStopWords
}

@Composable
internal fun rememberTrailStopLine(distanceUnit: DistanceUnit): TrailStopLine {
    val resources = LocalResources.current
    return remember(resources, distanceUnit) { TrailStopLine(ResourceTrailStopWords(resources), distanceUnit) }
}

/**
 * What a stop says in words: its heading, and the line under it. One place, because three things
 * say it (the stop's row, its numbered map pin, and its place card), and a hiker reading two of them
 * at once must be told one thing.
 *
 * ## A heading for a spot nothing names
 *
 * A stop on a hillside often has no name to be found; see [TrailStopNamer] for the places one is
 * looked for. What it has, once the elevation squares answer, is a height, and *Point at 1,420 m*
 * tells it from the stop before it where *Stop 3* beside *Stop 2* did not. Only a stop between the
 * ends reads that way: an unnamed start is *Start*, which says more than its height, and carries the
 * height underneath. The role is then said under any heading that is not the role itself.
 */
class TrailStopLine(private val words: TrailStopWords, private val distanceUnit: DistanceUnit) {
    /** What TalkBack reads for another way between two stops, taking [spokenTime] for the trip. */
    fun alternativeRoute(spokenTime: String): String = words.alternativeRoute(spokenTime)

    fun heading(name: String, heightMeters: Double?, role: TrailStopRole): String = when {
        name.isNotBlank() -> name
        headingHeight(name, heightMeters, role) != null ->
            words.pointAt(HikeMetricsFormatter.formatElevation(requireNotNull(heightMeters), distanceUnit))
        else -> words.role(role)
    }

    /** The line under the heading, or `null` when there is nothing to add to it. */
    fun detail(name: String, heightMeters: Double?, role: TrailStopRole, alongMeters: Double): String? {
        val parts = listOfNotNull(
            hiddenRole(name, heightMeters, role),
            detailHeight(name, heightMeters, role)?.let { HikeMetricsFormatter.formatElevation(it, distanceUnit) },
            alongMeters.takeIf { it > 0.0 }?.let {
                words.alongRoute(HikeMetricsFormatter.formatDistance(it, distanceUnit))
            }
        )
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    /**
     * The same facts for TalkBack: the role whenever the heading is not it, the height with its unit
     * said in full, and how far along the route the stop is.
     */
    fun spokenDetail(name: String, heightMeters: Double?, role: TrailStopRole, alongMeters: Double): List<String> =
        listOfNotNull(
            hiddenRole(name, heightMeters, role),
            detailHeight(name, heightMeters, role)?.let {
                HikeMetricsFormatter.formatSpokenElevation(it, distanceUnit)
            },
            alongMeters.takeIf { it > 0.0 }?.let {
                words.alongRoute(HikeMetricsFormatter.formatDistance(it, distanceUnit))
            }
        )

    /** What a numbered map pin says to TalkBack: its heading, then its role and height. */
    fun pinLabel(name: String, heightMeters: Double?, role: TrailStopRole): String =
        (listOf(heading(name, heightMeters, role)) + spokenDetail(name, heightMeters, role, alongMeters = 0.0))
            .joinToString(", ")

    private fun headingHeight(name: String, heightMeters: Double?, role: TrailStopRole): Double? =
        heightMeters?.takeIf { name.isBlank() && role is TrailStopRole.Stop && it.isFinite() }

    private fun detailHeight(name: String, heightMeters: Double?, role: TrailStopRole): Double? =
        heightMeters?.takeIf { it.isFinite() && headingHeight(name, heightMeters, role) == null }

    private fun hiddenRole(name: String, heightMeters: Double?, role: TrailStopRole): String? {
        val roleWord = words.role(role)
        return roleWord.takeIf { heading(name, heightMeters, role) != it }
    }
}
