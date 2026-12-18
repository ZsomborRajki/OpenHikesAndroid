package app.openhikes.core.ui.format

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.res.stringResource
import app.openhikes.core.model.LegalLinks
import app.openhikes.core.ui.R

/**
 * The privacy policy, the terms and the support page in the language the app's strings are shown
 * in, which is not always the language the hiker asked for.
 *
 * Android tells an app which languages were asked for (the phone's list, or the one picked for
 * OpenHikes alone in its per-app language setting), not which of the app's translations it chose
 * from them: a phone set to a language the app does not ship shows the English strings, one set
 * to `de-AT` shows `values-de`, and Portuguese with no country shows Brazil's. So the app asks its
 * own resources:
 * `app_language_tag` is set in every translation to that translation's tag in
 * `locales_config.xml`, and Android picks it by the same rules, at the same moment, as every other
 * string on the screen. A screen that says *Datenschutzerklärung* opens the German policy.
 */
@Composable
@ReadOnlyComposable
fun legalPages(): LegalLinks.PageLanguage = LegalLinks.pageLanguage(stringResource(R.string.app_language_tag))

/** [legalPages] for a screen outside Compose. */
fun Context.legalPages(): LegalLinks.PageLanguage = LegalLinks.pageLanguage(getString(R.string.app_language_tag))
