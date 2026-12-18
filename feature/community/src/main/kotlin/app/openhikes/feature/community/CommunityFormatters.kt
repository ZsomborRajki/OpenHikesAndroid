package app.openhikes.feature.community

import android.content.Context
import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.CuratedTrailFacts
import app.openhikes.core.model.CuratedTrailNotice
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.TrailShape
import app.openhikes.core.model.TrailWaymark
import app.openhikes.core.model.WaymarkColor
import app.openhikes.core.ui.format.HikeMetricsFormatter
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * Pure formatting helpers for Community rows, facts, notices, dates, and Wikimedia Commons credits.
 */
object CommunityFormatters {
    fun formatWaymark(context: Context, waymark: TrailWaymark): String? {
        val colorLabel = waymark.color?.let { formatWaymarkColor(context, it) }
        val ref = waymark.ref?.takeIf { it.isNotBlank() }
        return when {
            colorLabel != null && ref != null ->
                context.getString(R.string.community_waymark_color_and_ref, colorLabel, ref)
            colorLabel != null ->
                context.getString(R.string.community_waymark_color_only, colorLabel)
            ref != null ->
                context.getString(R.string.community_waymark_ref_only, ref)
            else -> null
        }
    }

    fun formatWaymarkColor(context: Context, color: WaymarkColor): String = when (color) {
        WaymarkColor.BLACK -> context.getString(R.string.community_waymark_color_black)
        WaymarkColor.BLUE -> context.getString(R.string.community_waymark_color_blue)
        WaymarkColor.BROWN -> context.getString(R.string.community_waymark_color_brown)
        WaymarkColor.GRAY -> context.getString(R.string.community_waymark_color_gray)
        WaymarkColor.GREEN -> context.getString(R.string.community_waymark_color_green)
        WaymarkColor.ORANGE -> context.getString(R.string.community_waymark_color_orange)
        WaymarkColor.PURPLE -> context.getString(R.string.community_waymark_color_purple)
        WaymarkColor.RED -> context.getString(R.string.community_waymark_color_red)
        WaymarkColor.WHITE -> context.getString(R.string.community_waymark_color_white)
        WaymarkColor.YELLOW -> context.getString(R.string.community_waymark_color_yellow)
    }

    fun formatShape(context: Context, shape: TrailShape): String = when (shape) {
        TrailShape.LOOP -> context.getString(R.string.community_shape_loop)
        TrailShape.POINT_TO_POINT -> context.getString(R.string.community_shape_point_to_point)
    }

    fun formatBetween(context: Context, facts: CuratedTrailFacts): String? {
        val from = facts.from?.takeIf { it.isNotBlank() }
        val to = facts.to?.takeIf { it.isNotBlank() }
        return when {
            from != null && to != null -> context.getString(R.string.community_between_both, from, to)
            from != null -> context.getString(R.string.community_between_from, from)
            to != null -> context.getString(R.string.community_between_to, to)
            else -> null
        }
    }

    /**
     * A row's second line: its distance, who published it, its waymark and shape, and how many
     * photos it has, each only when there is one, in the iOS app's order.
     */
    fun formatListingSubtitle(context: Context, listing: CommunityListing, distanceUnit: DistanceUnit): String {
        val parts = ArrayList<String>(4)
        if (listing.distanceMeters > 0.0) {
            parts.add(HikeMetricsFormatter.formatDistance(listing.distanceMeters, distanceUnit))
        }
        listing.publication?.authorName?.takeIf { it.isNotBlank() }?.let {
            parts.add(context.getString(R.string.community_row_by_author, it))
        }
        listing.facts.shape?.let { parts.add(formatShape(context, it)) }
        listing.facts.waymark?.let { formatWaymark(context, it)?.let(parts::add) }
        listing.publication?.photoCount?.takeIf { it > 0 }?.let { count ->
            parts.add(context.resources.getQuantityString(R.plurals.commons_photo_group_count, count, count))
        }
        return parts.joinToString(separator = " · ")
    }

    /**
     * Who to thank for a listing: the people who mapped a curated route, or the hiker who shared a
     * published one and the day they walked it, either alone when the other is unknown.
     */
    fun formatListingCredit(context: Context, listing: CommunityListing): String {
        val publication = listing.publication ?: return context.getString(R.string.community_preview_credit)
        val name = publication.authorName.takeIf { it.isNotBlank() }
        val day = publication.hikeDateEpochMillis?.let { formatDate(it) }
        return when {
            name != null && day != null -> context.getString(R.string.community_preview_shared_by_on, name, day)
            name != null -> context.getString(R.string.community_preview_shared_by, name)
            else -> day.orEmpty()
        }
    }

    /**
     * A photo's credit line: a Commons file's author and license, or, for a photo a hiker shared,
     * which carries no license, the hiker alone.
     */
    fun formatCreditLine(context: Context, credit: CommonsPhotoCredit): String {
        val author = credit.author?.takeIf { it.isNotBlank() }
        val license = credit.license.name.takeIf { it.isNotBlank() }
        return when {
            license == null && author != null -> context.getString(R.string.community_photo_credit_shared, author)
            license == null -> context.getString(R.string.commons_photo_title)
            author != null -> context.getString(R.string.community_photo_credit_with_author, author, license)
            else -> context.getString(R.string.community_photo_credit_no_author, license)
        }
    }

    fun formatNotice(context: Context, notice: CuratedTrailNotice): String = when (notice) {
        CuratedTrailNotice.NoTrails -> context.getString(R.string.community_notice_no_trails)
        CuratedTrailNotice.Offline -> context.getString(R.string.community_notice_offline)
        CuratedTrailNotice.RateLimited -> context.getString(R.string.community_notice_rate_limited)
        CuratedTrailNotice.Unavailable -> context.getString(R.string.community_notice_unavailable)
        is CuratedTrailNotice.Incomplete -> when (notice.outage) {
            CuratedTrailOutage.RATE_LIMITED -> context.getString(R.string.community_notice_rate_limited)
            CuratedTrailOutage.OFFLINE,
            CuratedTrailOutage.UNAVAILABLE -> context.getString(R.string.community_notice_incomplete)
        }
    }

    fun formatDate(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault()
    ): String {
        val formatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
        return Instant.ofEpochMilli(epochMillis).atZone(zoneId).toLocalDate().format(formatter)
    }
}
