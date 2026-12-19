package app.openhikes.feature.map

import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.MapStyle
import app.openhikes.core.model.ProBillingPeriod
import app.openhikes.core.model.ProOffer
import app.openhikes.core.model.ProRestoreOutcome
import app.openhikes.core.model.ProStoreAvailability
import app.openhikes.core.ui.components.SheetHeader
import app.openhikes.core.ui.components.SheetHeaderNavigation
import app.openhikes.core.ui.format.legalPages
import app.openhikes.core.ui.format.mapStyleDisplayName
import app.openhikes.core.ui.testing.OpenHikesTestTags
import java.util.Locale

private val FeatureSpacing = 14.dp
private val FeatureGlyphSide = 44.dp
private val FeatureGlyphCorner = 10.dp
private val FeatureIconSize = 24.dp
private val CardCornerRadius = 20.dp
private val CardPadding = 16.dp
private val TouchTarget = 48.dp
private val TextSpacing = 4.dp
private val HeaderIconSize = 40.dp

/**
 * Stateful route for the OpenHikes Pro paywall. It closes itself once Pro is unlocked, whether by a
 * purchase, a restore, or Google Play answering while it was open.
 */
@Composable
fun ProPaywallRoute(
    onClose: () -> Unit,
    onUnlocked: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ProPaywallViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current
    val currentOnUnlocked by rememberUpdatedState(onUnlocked)
    LaunchedEffect(uiState.isSubscribed) {
        if (uiState.isSubscribed) currentOnUnlocked()
    }
    ProPaywallScreen(
        uiState = uiState,
        onClose = onClose,
        onSubscribe = viewModel::onSubscribe,
        onRestore = viewModel::onRestore,
        onOpenUrl = { url -> runCatching { uriHandler.openUri(url) } },
        manageSubscriptionUrl = viewModel.manageSubscriptionUrl,
        onTryAgain = viewModel::onTryAgain,
        onDismissRestoreOutcome = viewModel::onDismissRestoreOutcome,
        modifier = modifier
    )
}

/**
 * The one screen that sells anything, reached only from a locked map card and Settings.
 *
 * It lists every map Pro unlocks in this build and nothing else, says what the money is for (the
 * commercial maps bill per view, and OpenStreetMap's own servers are donated), and states what
 * Google Play's subscription policy asks for next to the button: the price and period from Play,
 * a free trial's length and what follows it, automatic renewal, and where to cancel. Close and
 * predictive back leave it at any point, and everything else in OpenHikes stays free.
 *
 * The offer, with those terms and any message about buying, stays pinned under the scrolling list
 * of what Pro gives, or leads the screen where the window is too short for both, so it is never
 * below the fold; see [PaywallBody]. Restore, Manage and the legal links end the list.
 */
@Composable
fun ProPaywallScreen(
    uiState: ProPaywallUiState,
    onClose: () -> Unit,
    onSubscribe: () -> Unit,
    onRestore: () -> Unit,
    onOpenUrl: (String) -> Unit,
    manageSubscriptionUrl: String,
    modifier: Modifier = Modifier,
    onTryAgain: () -> Unit = {},
    onDismissRestoreOutcome: () -> Unit = {}
) {
    val onManage = { onOpenUrl(manageSubscriptionUrl) }
    Column(modifier = modifier.fillMaxSize()) {
        SheetHeader(
            title = stringResource(R.string.pro_paywall_title),
            navigation = SheetHeaderNavigation.CLOSE,
            onNavigate = onClose,
            navigationTestTag = OpenHikesTestTags.PRO_PAYWALL_CLOSE
        )
        PaywallBody(
            modifier = Modifier.weight(1f),
            offerKey = OfferContent(uiState.message, uiState.offer, uiState.isLoadingOffer, uiState.showsSubscribe),
            list = {
                PaywallHeader()
                PaywallFeatures(
                    styles = uiState.proStyles,
                    showsKeepsOsmFree = uiState.showsKeepsOpenStreetMapFree
                )
                PaywallRestoreRow(
                    canRestore = uiState.canRestore,
                    showsManage = uiState.status.store != ProStoreAvailability.UNAVAILABLE,
                    onRestore = onRestore,
                    onManage = onManage
                )
                PaywallLegalLinks(onOpenUrl = onOpenUrl)
            },
            offer = {
                PaywallOffer(
                    uiState = uiState,
                    onSubscribe = onSubscribe,
                    onTryAgain = onTryAgain,
                    onManage = onManage
                )
            }
        )
    }
    if (uiState.restoreOutcome == ProRestoreOutcome.NOTHING_TO_RESTORE) {
        NothingToRestoreDialog(onDismiss = onDismissRestoreOutcome)
    }
}

/** What the offer shows: when it changes, the paywall brings it into view. */
private data class OfferContent(
    val message: ProPaywallMessage?,
    val offer: ProOffer?,
    val isLoadingOffer: Boolean,
    val showsSubscribe: Boolean
)

@Composable
private fun PaywallHeader() {
    Column(verticalArrangement = Arrangement.spacedBy(TextSpacing)) {
        Icon(
            painter = painterResource(OpenHikesIcons.Landscape),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(HeaderIconSize)
        )
        Text(
            text = stringResource(R.string.pro_paywall_header),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() }
        )
        Text(
            text = stringResource(R.string.pro_paywall_subheader),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** One row per map Pro unlocks: the name and the Map Modes summary, word for word. */
@Composable
private fun PaywallFeatures(styles: List<MapStyle>, showsKeepsOsmFree: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(FeatureSpacing)) {
        for (style in styles) {
            PaywallFeatureRow(
                title = mapStyleDisplayName(style.id),
                detail = mapStyleSummaryText(style.id),
                testTag = OpenHikesTestTags.proPaywallFeature(style.id)
            ) {
                MapStyleSwatch(styleId = style.id)
            }
        }
        if (showsKeepsOsmFree) {
            PaywallFeatureRow(
                title = stringResource(R.string.pro_paywall_keeps_osm_free_title),
                detail = stringResource(R.string.pro_paywall_keeps_osm_free_body),
                testTag = OpenHikesTestTags.PRO_PAYWALL_KEEPS_OSM_FREE
            ) {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxSize()) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painter = painterResource(OpenHikesIcons.Map),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(FeatureIconSize)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PaywallFeatureRow(title: String, detail: String, testTag: String, glyph: @Composable () -> Unit) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(FeatureSpacing),
        verticalAlignment = Alignment.Top,
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .testTag(testTag)
    ) {
        Box(
            modifier = Modifier
                .size(FeatureGlyphSide)
                .clip(RoundedCornerShape(FeatureGlyphCorner))
        ) {
            glyph()
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun PaywallMessageCard(
    message: ProPaywallMessage,
    onTryAgain: () -> Unit,
    onManage: () -> Unit,
    modifier: Modifier = Modifier
) {
    val text = stringResource(
        when (message) {
            ProPaywallMessage.NO_GOOGLE_PLAY -> R.string.pro_paywall_no_google_play
            ProPaywallMessage.ON_HOLD -> R.string.pro_paywall_on_hold
            ProPaywallMessage.PENDING -> R.string.pro_paywall_pending
            ProPaywallMessage.PURCHASE_FAILED -> R.string.pro_paywall_purchase_failed
            ProPaywallMessage.RESTORE_FAILED -> R.string.pro_paywall_restore_failed
            ProPaywallMessage.NOT_FOR_SALE, ProPaywallMessage.STORE_UNREACHABLE -> R.string.pro_paywall_unavailable
        }
    )
    val isProblem = message == ProPaywallMessage.PURCHASE_FAILED || message == ProPaywallMessage.RESTORE_FAILED
    val colors = MaterialTheme.colorScheme
    Surface(
        color = if (isProblem) colors.errorContainer else colors.secondaryContainer,
        contentColor = if (isProblem) colors.onErrorContainer else colors.onSecondaryContainer,
        shape = RoundedCornerShape(CardCornerRadius),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(CardPadding), verticalArrangement = Arrangement.spacedBy(TextSpacing)) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    // Said when it appears, wherever TalkBack's focus is: it explains a change to
                    // Subscribe the hiker may not be looking at.
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag(OpenHikesTestTags.PRO_PAYWALL_MESSAGE)
            )
            when (message) {
                ProPaywallMessage.ON_HOLD -> TextButton(
                    onClick = onManage,
                    modifier = Modifier.defaultMinSize(minHeight = TouchTarget)
                ) { Text(text = stringResource(R.string.pro_paywall_manage)) }
                ProPaywallMessage.NOT_FOR_SALE,
                ProPaywallMessage.STORE_UNREACHABLE,
                ProPaywallMessage.PURCHASE_FAILED,
                ProPaywallMessage.RESTORE_FAILED -> TextButton(
                    onClick = onTryAgain,
                    modifier = Modifier.defaultMinSize(minHeight = TouchTarget)
                ) { Text(text = stringResource(R.string.pro_paywall_try_again)) }
                ProPaywallMessage.NO_GOOGLE_PLAY, ProPaywallMessage.PENDING -> Unit
            }
        }
    }
}

/**
 * Anything the screen has to say about buying, the price Google Play quotes, what happens after it,
 * and the button that buys exactly that. Laid flat on the sheet rather than in a card of its own: it
 * is pinned under the list, and a card's margins would cost a landscape phone its list. Every fact
 * Google Play asks to be shown with a price is here (the price and period, a trial's length and
 * what follows it, automatic renewal, where to cancel, and that the rest of OpenHikes needs no
 * subscription), so wherever the offer is, they are with it.
 */
@Composable
private fun PaywallOffer(
    uiState: ProPaywallUiState,
    onSubscribe: () -> Unit,
    onTryAgain: () -> Unit,
    onManage: () -> Unit,
    modifier: Modifier = Modifier
) {
    val offer = uiState.offer
    val hasTrial = offer?.freeTrial != null
    val renewalRes = if (hasTrial) R.string.pro_paywall_trial_renewal else R.string.pro_paywall_renewal
    val subscribeRes = if (hasTrial) R.string.pro_paywall_start_trial else R.string.pro_paywall_subscribe
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(TextSpacing),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        uiState.message?.let { message ->
            PaywallMessageCard(
                message = message,
                onTryAgain = onTryAgain,
                onManage = onManage,
                modifier = Modifier.padding(bottom = TextSpacing)
            )
        }
        if (offer != null) {
            Text(
                text = offerPriceText(offer),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag(OpenHikesTestTags.PRO_PAYWALL_PRICE)
            )
            Text(
                text = stringResource(renewalRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag(OpenHikesTestTags.PRO_PAYWALL_RENEWAL)
            )
        } else if (uiState.isLoadingOffer) {
            Text(
                text = stringResource(R.string.map_modes_pro_checking),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
        // Google Play asks for whether a subscription is required to use the app beside the price,
        // with no action needed to read it; scrolling the list to its subheader would be one.
        // Without Google Play the message already says it.
        if (uiState.message != ProPaywallMessage.NO_GOOGLE_PLAY) {
            Text(
                text = stringResource(R.string.pro_paywall_stays_free),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag(OpenHikesTestTags.PRO_PAYWALL_STAYS_FREE)
            )
        }
        if (uiState.showsSubscribe) {
            Button(
                onClick = onSubscribe,
                enabled = uiState.canSubscribe,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = TextSpacing)
                    .defaultMinSize(minHeight = TouchTarget)
                    .testTag(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE)
            ) {
                Text(text = stringResource(subscribeRes), textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun offerPriceText(offer: ProOffer): String {
    val trial = offer.freeTrial
    return if (trial == null) {
        stringResource(R.string.pro_paywall_price, offer.formattedPrice)
    } else {
        stringResource(
            R.string.pro_paywall_trial_price,
            formatTrialLength(trial, LocalLocale.current.platformLocale),
            offer.formattedPrice
        )
    }
}

/** A free trial's length in the hiker's language, such as "1 week" or "7 days". */
internal fun formatTrialLength(period: ProBillingPeriod, locale: Locale): String {
    val unit = when (period.unit) {
        ProBillingPeriod.Unit.DAY -> MeasureUnit.DAY
        ProBillingPeriod.Unit.WEEK -> MeasureUnit.WEEK
        ProBillingPeriod.Unit.MONTH -> MeasureUnit.MONTH
        ProBillingPeriod.Unit.YEAR -> MeasureUnit.YEAR
    }
    return MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.WIDE).format(Measure(period.count, unit))
}

@Composable
private fun PaywallRestoreRow(canRestore: Boolean, showsManage: Boolean, onRestore: () -> Unit, onManage: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth()
    ) {
        TextButton(
            onClick = onRestore,
            enabled = canRestore,
            modifier = Modifier
                .defaultMinSize(minHeight = TouchTarget)
                .testTag(OpenHikesTestTags.PRO_PAYWALL_RESTORE)
        ) {
            Text(text = stringResource(R.string.pro_paywall_restore), textAlign = TextAlign.Center)
        }
        if (showsManage) {
            TextButton(
                onClick = onManage,
                modifier = Modifier
                    .defaultMinSize(minHeight = TouchTarget)
                    .testTag(OpenHikesTestTags.PRO_PAYWALL_MANAGE)
            ) {
                Text(text = stringResource(R.string.pro_paywall_manage), textAlign = TextAlign.Center)
            }
        }
        Text(
            text = stringResource(R.string.pro_paywall_unlocks_everywhere),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PaywallLegalLinks(onOpenUrl: (String) -> Unit) {
    // The pages in the language this screen is shown in, as Settings opens them.
    val legalPages = legalPages()
    FlowRow(
        horizontalArrangement = Arrangement.Center,
        modifier = Modifier.fillMaxWidth()
    ) {
        TextButton(
            onClick = { onOpenUrl(legalPages.termsUrl) },
            modifier = Modifier
                .defaultMinSize(minHeight = TouchTarget)
                .testTag(OpenHikesTestTags.PRO_PAYWALL_TERMS)
        ) {
            Text(text = stringResource(R.string.pro_paywall_terms))
        }
        TextButton(
            onClick = { onOpenUrl(legalPages.privacyPolicyUrl) },
            modifier = Modifier
                .defaultMinSize(minHeight = TouchTarget)
                .testTag(OpenHikesTestTags.PRO_PAYWALL_PRIVACY)
        ) {
            Text(text = stringResource(R.string.pro_paywall_privacy))
        }
    }
}

/**
 * Shown only when Google Play was asked and said this account owns nothing. A restore that never
 * reached Play says so on the screen instead: telling a paying hiker to switch accounts over a
 * dropped connection would be a guess.
 */
@Composable
private fun NothingToRestoreDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(OpenHikesTestTags.PRO_PAYWALL_NOTHING_TO_RESTORE),
        icon = { Icon(painter = painterResource(OpenHikesIcons.Info), contentDescription = null) },
        title = { Text(text = stringResource(R.string.pro_paywall_nothing_to_restore_title)) },
        text = { Text(text = stringResource(R.string.pro_paywall_nothing_to_restore_body)) },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minWidth = TouchTarget, minHeight = TouchTarget)
            ) {
                Text(text = stringResource(R.string.pro_paywall_ok))
            }
        }
    )
}
