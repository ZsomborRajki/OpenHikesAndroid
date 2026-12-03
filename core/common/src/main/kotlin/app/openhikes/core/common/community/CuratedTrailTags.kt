package app.openhikes.core.common.community

import app.openhikes.core.common.BoundedText
import app.openhikes.core.common.HikeTitle
import app.openhikes.core.common.TextBound
import app.openhikes.core.model.CuratedTrailFacts
import app.openhikes.core.model.TrailShape
import app.openhikes.core.model.TrailWaymark
import app.openhikes.core.model.WaymarkColor
import java.net.URI
import java.util.Locale

/**
 * Extracts bounded titles, notes, and structured hiking facts from OpenStreetMap `route=hiking`
 * relation tags using [HikeTitle] and [BoundedText] rules.
 */
object CuratedTrailTags {
    fun title(tags: Map<String, String>): String? = HikeTitle.bounded(tags["name"])

    fun notes(tags: Map<String, String>): String? =
        BoundedText.bounded(tags["description"] ?: tags["note"], TextBound.NOTES)

    fun facts(tags: Map<String, String>): CuratedTrailFacts {
        val osmcColor = tags["osmc:symbol"]
            ?.substringBefore(':')
            ?.let(WaymarkColor::fromTag)
        val color = osmcColor ?: WaymarkColor.fromTag(tags["colour"] ?: tags["color"])
        val ref = BoundedText.bounded(tags["ref"], TextBound.CREDIT)
        val waymark = if (color != null || ref != null) TrailWaymark(color = color, ref = ref) else null
        val shape = when (tags["roundtrip"]?.trim()?.lowercase(Locale.ROOT)) {
            "yes" -> TrailShape.LOOP
            "no" -> TrailShape.POINT_TO_POINT
            else -> null
        }
        return CuratedTrailFacts(
            waymark = waymark,
            shape = shape,
            from = BoundedText.bounded(tags["from"], TextBound.CREDIT),
            to = BoundedText.bounded(tags["to"], TextBound.CREDIT),
            via = BoundedText.bounded(tags["via"], TextBound.CREDIT),
            operatorName = BoundedText.bounded(tags["operator"], TextBound.CREDIT),
            websiteUrl = safeWebUrl(tags["website"] ?: tags["contact:website"] ?: tags["url"])
        )
    }

    fun safeWebUrl(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() }
        val uri = trimmed?.let { runCatching { URI(it) }.getOrNull() }
        val scheme = uri?.scheme?.lowercase(Locale.ROOT)
        val valid = (scheme == "https" || scheme == "http") && !uri.host.isNullOrBlank()
        return if (valid) trimmed else null
    }
}
