package app.openhikes.widget

import android.graphics.Color
import android.util.TypedValue
import android.widget.RemoteViews
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.appwidget.AndroidRemoteViews
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import app.openhikes.R
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.TrailWidgetSizeClass
import app.openhikes.core.model.shareBehind
import app.openhikes.core.model.statsProfile
import app.openhikes.core.ui.format.TrailWidgetFooter

/** The foot of a Trail widget [size] large: [trail]'s, or a recording's with none. */
@Composable
internal fun glanceFoot(
    size: DpSize,
    sizeClass: TrailWidgetSizeClass,
    footer: TrailWidgetFooter?,
    trail: SharedTrailSnapshot? = null
): TrailWidgetFoot = TrailWidgetFoot.of(
    sizeClass = sizeClass,
    widthDp = size.width.value,
    heightDp = size.height.value,
    fontScale = LocalContext.current.resources.configuration.fontScale,
    footer = footer,
    hasRibbon = trail?.statsProfile != null,
    hasBar = trail?.barFraction != null
)

/** The shape of the trail's climb on the widget's bottom edge, with the hiker on it while there is one. */
@Composable
internal fun GlanceRibbon(snapshot: SharedTrailSnapshot, tintColor: Int, foot: TrailWidgetFoot) {
    val profile = snapshot.statsProfile ?: return
    val behind = snapshot.shareBehind
    val pixels = TrailWidgetPixels.ribbon(
        LocalSize.current.width.value,
        foot.ribbonHeightDp.toFloat(),
        LocalContext.current.resources.displayMetrics.density
    )
    val density = pixels.density
    val widthPx = pixels.widthPx
    val heightPx = pixels.heightPx
    val sideInsetPx = foot.sizeClass.paddingDp * density
    val ribbonModifier = GlanceModifier.fillMaxWidth().height(foot.ribbonHeightDp.dp)
    Column(modifier = GlanceModifier.fillMaxSize().padding(bottom = foot.creditHeightDp.dp)) {
        Spacer(modifier = GlanceModifier.defaultWeight())
        Box(modifier = ribbonModifier) {
            Image(
                provider = ImageProvider(
                    TrailRibbonRenderer.renderGround(profile, widthPx, heightPx, sideInsetPx, density)
                ),
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurfaceVariant),
                modifier = ribbonModifier
            )
            if (behind != null) {
                Image(
                    provider = ImageProvider(
                        TrailRibbonRenderer.renderBehind(
                            profile = profile,
                            behind = behind,
                            tintColorArgb = tintColor,
                            widthPx = widthPx,
                            heightPx = heightPx,
                            sideInsetPx = sideInsetPx,
                            density = density
                        )
                    ),
                    contentDescription = null,
                    contentScale = ContentScale.FillBounds,
                    modifier = ribbonModifier
                )
            }
        }
    }
}

/** A map label at the picture's scale, in the launcher's text color. Keep provider names whole. */
@Composable
internal fun GlanceMapCredit(map: TrailWidgetMap) {
    val foot = map.foot
    Box(modifier = GlanceModifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        Text(
            text = map.creditText,
            style = TextStyle(
                color = GlanceTheme.colors.onSurfaceVariant,
                fontSize = (TrailWidgetFoot.CREDIT_DP / foot.textScale).sp,
                textAlign = TextAlign.Center
            ),
            modifier = GlanceModifier.fillMaxWidth().height(foot.creditHeightDp.dp),
            maxLines = map.creditLines
        )
    }
}

/**
 * The bottom line. [clockOffsetMillis] turns a time of day into the device's elapsed realtime, for a
 * recording's clock.
 */
@Composable
internal fun GlanceFooterLine(footer: TrailWidgetFooter, foot: TrailWidgetFoot, clockOffsetMillis: Long = 0L) {
    Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (footer.isPaused) {
            GlanceFooterGlyph(icon = OpenHikesIcons.Pause, tint = GlanceTheme.colors.onSurface)
        }
        when (val lead = footer.lead) {
            is TrailWidgetFooter.Lead.Clock -> RecordingClock(
                baseMillis = lead.startEpochMillis + clockOffsetMillis,
                sizeSp = foot.leadSp,
                modifier = GlanceModifier.defaultWeight()
            )
            is TrailWidgetFooter.Lead.Words -> Text(
                text = lead.text,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = foot.leadSp.sp,
                    fontWeight = FontWeight.Bold
                ),
                maxLines = 1,
                modifier = GlanceModifier.defaultWeight()
            )
        }
        val arrival = footer.arrival
        val metric = footer.metric?.takeIf { foot.showsMetric }
        when {
            arrival != null && foot.arrival == TrailWidgetFoot.ArrivalForm.WORDS -> GlanceFooterTrailing(arrival.words)
            arrival != null && foot.arrival == TrailWidgetFoot.ArrivalForm.TIME -> {
                GlanceFooterGlyph(icon = OpenHikesIcons.Flag, tint = GlanceTheme.colors.onSurfaceVariant)
                GlanceFooterTrailing(arrival.time)
            }
            metric != null -> {
                GlanceFooterGlyph(icon = iconForMetric(metric.kind), tint = GlanceTheme.colors.onSurfaceVariant)
                GlanceFooterTrailing(metric.value)
            }
        }
    }
}

@Composable
private fun GlanceFooterTrailing(text: String) {
    Text(
        text = text,
        style = TextStyle(
            color = GlanceTheme.colors.onSurfaceVariant,
            fontSize = TrailWidgetFoot.TRAILING_SP.sp,
            fontWeight = FontWeight.Medium
        ),
        maxLines = 1
    )
}

@Composable
private fun GlanceFooterGlyph(icon: Int, tint: ColorProvider) {
    Row {
        Image(
            provider = ImageProvider(icon),
            contentDescription = null,
            colorFilter = ColorFilter.tint(tint),
            modifier = GlanceModifier.size(TrailWidgetFoot.GLYPH_DP.dp)
        )
        Spacer(modifier = GlanceModifier.width(TrailWidgetFoot.GLYPH_GAP_DP.dp))
    }
}

/**
 * The recording's clock, ticked by the launcher from [baseMillis] of elapsed realtime with no redraw.
 *
 * Glance has no clock of its own, and `RemoteViews` takes the platform's `Chronometer` only from an
 * XML layout, so this is the one place the app inflates one.
 */
@Composable
private fun RecordingClock(baseMillis: Long, sizeSp: Float, modifier: GlanceModifier = GlanceModifier) {
    val packageName = LocalContext.current.packageName
    val clock = remember(packageName, baseMillis, sizeSp) {
        RemoteViews(packageName, R.layout.widget_recording_clock).apply {
            setChronometer(R.id.widget_recording_clock, baseMillis, null, true)
            setTextViewTextSize(R.id.widget_recording_clock, TypedValue.COMPLEX_UNIT_SP, sizeSp)
            // As a resource the launcher resolves, so it follows a switch to dark with no redraw.
            setColor(R.id.widget_recording_clock, "setTextColor", R.color.widget_recording_clock)
        }
    }
    AndroidRemoteViews(remoteViews = clock, modifier = modifier)
}

/** How far along a route with no heights the hiker is: it has no climb to draw that on. */
@Composable
internal fun GlanceProgressBar(
    snapshot: SharedTrailSnapshot,
    tintColor: Int,
    foot: TrailWidgetFoot,
    isUnderWords: Boolean
) {
    val fraction = snapshot.barFraction ?: return
    val widthDp = LocalSize.current.width.value - foot.sizeClass.paddingDp * 2
    val density = LocalContext.current.resources.displayMetrics.density
    val pixels = TrailWidgetPixels.bar(widthDp, TrailWidgetFoot.BAR_HEIGHT_DP.toFloat(), density)
    if (isUnderWords) Spacer(modifier = GlanceModifier.height(TrailWidgetFoot.SPACING_DP.dp))
    val bar = GlanceModifier.fillMaxWidth().height(TrailWidgetFoot.BAR_HEIGHT_DP.dp)
    Box(modifier = bar) {
        Image(
            provider = ImageProvider(TrailStatsBitmapRenderer.renderBarTrack(pixels.widthPx, pixels.heightPx)),
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurfaceVariant),
            modifier = bar
        )
        Image(
            provider = ImageProvider(
                TrailStatsBitmapRenderer.renderBarFill(fraction, tintColor, pixels.widthPx, pixels.heightPx)
            ),
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = bar
        )
    }
}

internal val TRACK_LIGHT_ARGB = Color.argb(72, 0, 0, 0)
internal val TRACK_DARK_ARGB = Color.argb(96, 255, 255, 255)
