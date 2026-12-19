package app.openhikes.feature.settings

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.AppBuildInfo
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.ProEntitlement
import app.openhikes.core.model.ProStatus
import app.openhikes.core.model.ProStoreAvailability
import app.openhikes.core.testing.FakeMotionSensorAccess
import app.openhikes.core.testing.android.FakeBackgroundTrailTracking
import app.openhikes.core.testing.android.FakeHealthConnectGateway
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeKeptTileStore
import app.openhikes.core.testing.android.FakeLibraryBackupRepository
import app.openhikes.core.testing.android.FakeMapCacheRepository
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeProEntitlementRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Settings' OpenHikes Pro row: always there, opening the paywall or Google Play's subscription page. */
@RunWith(RobolectricTestRunner::class)
class SettingsProRowTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val openedUrls = mutableListOf<String>()
    private val uriHandler = object : UriHandler {
        override fun openUri(uri: String) {
            openedUrls += uri
        }
    }

    @Test
    fun withoutProTheRowOpensThePaywall() {
        var paywallOpens = 0
        setRoute(FakeProEntitlementRepository(FakeProEntitlementRepository.notSubscribed())) { paywallOpens += 1 }

        proRow()
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.ContentDescription,
                    listOf("OpenHikes Pro. Opens the subscription screen, where purchases can also be restored.")
                )
            )
            .assertHasClickAction()
            .performClick()

        assertThat(paywallOpens).isEqualTo(1)
        assertThat(openedUrls).isEmpty()
    }

    @Test
    fun withoutGooglePlayOrAnAnswerTheRowStillOpensThePaywall() {
        var paywallOpens = 0
        val repository = FakeProEntitlementRepository(
            ProStatus(entitlement = ProEntitlement.NOT_ENTITLED, store = ProStoreAvailability.UNAVAILABLE)
        )
        setRoute(repository) { paywallOpens += 1 }

        proRow().performClick()
        repository.setStatus(ProStatus())
        composeRule.waitForIdle()
        proRow().performClick()

        assertThat(paywallOpens).isEqualTo(2)
    }

    @Test
    fun aSubscriberSeesSubscribedAndTheRowOpensGooglePlaysSubscriptionPage() {
        var paywallOpens = 0
        val repository = FakeProEntitlementRepository(FakeProEntitlementRepository.subscribed())
        setRoute(repository) { paywallOpens += 1 }

        proRow()
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.ContentDescription,
                    listOf("OpenHikes Pro, Subscribed. Opens the Google Play subscription settings.")
                )
            )
            .performClick()

        assertThat(openedUrls).containsExactly(repository.manageSubscriptionUrl)
        assertThat(paywallOpens).isEqualTo(0)
    }

    private fun proRow() = composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_SCREEN).let {
        it.performScrollToKey("pro")
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_PRO_ROW).performScrollTo()
    }

    private fun setRoute(repository: FakeProEntitlementRepository, onOpenPaywall: () -> Unit) {
        val viewModel = SettingsViewModel(
            userSettingsRepository = FakeUserSettingsRepository(),
            offlineCountryRepository = FakeOfflineCountryRepository(),
            hikeRepository = FakeHikeRepository(),
            libraryBackupRepository = FakeLibraryBackupRepository(),
            mapCacheRepository = FakeMapCacheRepository(),
            appBuildInfo = AppBuildInfo(versionName = "0.1.0", versionCode = 1),
            healthConnectGateway = FakeHealthConnectGateway(),
            motionSensorAccess = FakeMotionSensorAccess(),
            proEntitlementRepository = repository,
            backgroundTrailTracking = FakeBackgroundTrailTracking(),
            keptTileStore = FakeKeptTileStore(),
            mapProviderKeys = MapProviderKeys.Empty
        )
        composeRule.setContent {
            CompositionLocalProvider(LocalUriHandler provides uriHandler) {
                OpenHikesTheme(dynamicColor = false) {
                    SettingsRoute(onClose = {}, onOpenPaywall = onOpenPaywall, viewModel = viewModel)
                }
            }
        }
    }
}
