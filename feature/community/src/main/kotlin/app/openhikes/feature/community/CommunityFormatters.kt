package app.openhikes.feature.community

import android.content.Context
import androidx.annotation.StringRes
import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.CuratedTrailFacts
import app.openhikes.core.model.CuratedTrailNotice
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.RouteShape
import app.openhikes.core.model.TrailShape
import app.openhikes.core.model.TrailWaymark
import app.openhikes.core.model.WaymarkColor
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.format.label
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
        TrailShape.LOOP -> context.getString(RouteShape.LOOP.label)
        TrailShape.POINT_TO_POINT -> context.getString(RouteShape.POINT_TO_POINT.label)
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

    fun formatListingSubtitle(context: Context, listing: CommunityListing, distanceUnit: DistanceUnit): String {
        val parts = ArrayList<String>(4)
        if (listing.distanceMeters > 0.0) {
            parts.add(HikeMetricsFormatter.formatDistance(listing.distanceMeters, distanceUnit))
        } else if (listing.isListedOnly) {
            parts.add(context.getString(app.openhikes.core.ui.R.string.community_listing_route_not_loaded))
        }
        listing.facts.shape?.let { parts.add(formatShape(context, it)) }
        listing.facts.waymark?.let { formatWaymark(context, it)?.let(parts::add) }
        return parts.joinToString(separator = " · ")
    }

    fun formatCreditLine(context: Context, credit: CommonsPhotoCredit): String {
        val author = credit.author?.takeIf { it.isNotBlank() }
        return if (author != null) {
            context.getString(R.string.community_photo_credit_with_author, author, credit.license.name)
        } else {
            context.getString(R.string.community_photo_credit_no_author, credit.license.name)
        }
    }

    fun formatNotice(context: Context, notice: CuratedTrailNotice): String = when (notice) {
        CuratedTrailNotice.NoTrails -> context.getString(R.string.community_notice_no_trails)
        CuratedTrailNotice.Offline -> context.getString(R.string.community_notice_offline)
        CuratedTrailNotice.DataSaver -> underDataSaver(context, R.string.community_notice_unavailable)
        CuratedTrailNotice.RateLimited -> context.getString(R.string.community_notice_rate_limited)
        CuratedTrailNotice.Unavailable -> context.getString(R.string.community_notice_unavailable)
        is CuratedTrailNotice.Incomplete -> when (notice.outage) {
            CuratedTrailOutage.RATE_LIMITED -> context.getString(R.string.community_notice_rate_limited)
            CuratedTrailOutage.DATA_SAVER -> underDataSaver(context, R.string.community_notice_incomplete)
            CuratedTrailOutage.OFFLINE,
            CuratedTrailOutage.UNAVAILABLE -> context.getString(R.string.community_notice_incomplete)
        }
    }

    /** What is missing, then that Data Saver is why. */
    private fun underDataSaver(context: Context, @StringRes missingRes: Int): String = context.getString(
        R.string.community_notice_with_cause,
        context.getString(missingRes),
        context.getString(R.string.community_outage_data_saver_title)
    )

    fun formatDate(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault()
    ): String {
        val formatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
        return Instant.ofEpochMilli(epochMillis).atZone(zoneId).toLocalDate().format(formatter)
    }
}
