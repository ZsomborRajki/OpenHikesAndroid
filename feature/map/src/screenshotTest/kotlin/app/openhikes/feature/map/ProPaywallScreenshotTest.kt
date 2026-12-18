package app.openhikes.feature.map

import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.ProBillingPeriod
import app.openhikes.core.model.ProEntitlement
import app.openhikes.core.model.ProOffer
import app.openhikes.core.model.ProOfferState
import app.openhikes.core.model.ProStatus
import app.openhikes.core.model.ProStoreAvailability
import app.openhikes.core.model.ProSubscription
import com.android.tools.screenshot.PreviewTest

private val previewKeys = MapProviderKeys(stadiaApiKey = "preview", thunderforestApiKey = "preview")

private val monthlyOffer = ProOffer(
    offerToken = "preview-monthly",
    formattedPrice = "$4.99",
    billingPeriod = ProSubscription.BILLING_PERIOD
)

private val forSale = ProStatus(
    entitlement = ProEntitlement.NOT_ENTITLED,
    store = ProStoreAvailability.AVAILABLE,
    offerState = ProOfferState.READY,
    offer = monthlyOffer
)

@PreviewTest
@Preview(name = "Paywall Light", showBackground = true, widthDp = 411, heightDp = 1200)
@Composable
fun ProPaywallLightPreview() {
    ProPaywallPreviewHost(darkTheme = false, status = forSale)
}

@PreviewTest
@Preview(name = "Paywall Free Trial Dark", showBackground = true, widthDp = 411, heightDp = 1200)
@Composable
fun ProPaywallFreeTrialDarkPreview() {
    ProPaywallPreviewHost(
        darkTheme = true,
        status = forSale.copy(
            offer = monthlyOffer.copy(freeTrial = ProBillingPeriod(1, ProBillingPeriod.Unit.WEEK))
        )
    )
}

@PreviewTest
@Preview(name = "Paywall No Google Play", showBackground = true, widthDp = 411, heightDp = 1200)
@Composable
fun ProPaywallNoGooglePlayPreview() {
    ProPaywallPreviewHost(
        darkTheme = false,
        status = ProStatus(
            entitlement = ProEntitlement.NOT_ENTITLED,
            store = ProStoreAvailability.UNAVAILABLE,
            offerState = ProOfferState.FAILED
        )
    )
}

@PreviewTest
@Preview(name = "Paywall Large Font 200%", showBackground = true, widthDp = 411, heightDp = 2400, fontScale = 2.0f)
@Composable
fun ProPaywallLargeFontPreview() {
    ProPaywallPreviewHost(darkTheme = false, status = forSale)
}

@Composable
private fun ProPaywallPreviewHost(darkTheme: Boolean, status: ProStatus) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            ProPaywallScreen(
                uiState = ProPaywallUiState(proStyles = MapStyleCatalog.proStyles(previewKeys), status = status),
                onClose = {},
                onSubscribe = {},
                onRestore = {},
                onOpenUrl = {},
                manageSubscriptionUrl = ProSubscription.manageUrl("app.openhikes")
            )
        }
    }
}
