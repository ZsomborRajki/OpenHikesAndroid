package app.openhikes.core.ui.format

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.openhikes.core.model.MapAttribution
import app.openhikes.core.model.MapAttributionCredit
import app.openhikes.core.model.MapCreditTopic
import app.openhikes.core.ui.R

/**
 * The words before a credit's name: the app's own description of a layer (`Land cover ©`) in the
 * hiker's language, or the provider's wording (`Maps ©`, `Data ©`, `©`) exactly as its terms word it.
 */
@Composable
fun MapAttributionCredit.prefixText(): String = when (topic) {
    MapCreditTopic.LAND_COVER -> stringResource(R.string.map_credit_land_cover_prefix)
    MapCreditTopic.HIKING_ROUTES -> stringResource(R.string.map_credit_hiking_routes_prefix)
    null -> prefix
}

/** The credit as one run of text, for TalkBack and wherever a link cannot be drawn. */
@Composable
fun MapAttributionCredit.creditText(): String = "${prefixText()} $title"

/** Every credit as one run of text, in order. */
@Composable
fun MapAttribution.creditsText(): String {
    val parts = credits.map { it.creditText() }
    return parts.joinToString(separator = ", ")
}
