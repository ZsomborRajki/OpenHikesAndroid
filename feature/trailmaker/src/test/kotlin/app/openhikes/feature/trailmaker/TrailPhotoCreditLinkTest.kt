package app.openhikes.feature.trailmaker

import android.app.Application
import android.content.Intent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.CommonsPhotoLicense
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.core.ui.testing.TrailPhotoTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The credit on a found photo opens the photo's Commons page, and costs nothing where nothing can. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class TrailPhotoCreditLinkTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun aCreditThatCannotBeOpenedLeavesTheCardAsItWas() {
        val asked = mutableListOf<String>()
        val noAppTakesLinks = object : UriHandler {
            override fun openUri(uri: String) {
                asked += uri
                throw IllegalArgumentException("Can't open $uri.")
            }
        }
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                CompositionLocalProvider(LocalUriHandler provides noAppTakesLinks) {
                    TrailPlaceCardContent(
                        card = photoCard(),
                        distanceUnit = DistanceUnit.METRIC,
                        onShare = { _, _ -> },
                        onAction = {}
                    )
                }
            }
        }

        composeRule.onNodeWithTag(TrailPhotoTestTags.TRAIL_PLACE_PHOTO_CREDIT).performClick()

        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_TITLE).assertIsDisplayed()
        composeRule.onNodeWithTag(TrailPhotoTestTags.TRAIL_PLACE_PHOTO_CREDIT).assertIsDisplayed().performClick()
        assertThat(asked).containsExactly(COMMONS_PAGE, COMMONS_PAGE)
    }

    /** The card is a window of its own, which has Compose's own link handler whatever is around it. */
    @Test
    fun theOpenCardStaysOnAPhoneWithNoBrowser() {
        shadowOf(application).checkActivities(true)
        showCardWindow()

        composeRule.onNodeWithTag(TrailPhotoTestTags.TRAIL_PLACE_PHOTO_CREDIT).performClick()

        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_TITLE).assertIsDisplayed()
        assertThat(shadowOf(application).nextStartedActivity).isNull()
    }

    @Test
    fun theCreditIsSpokenOnlyOnItsButtonEvenWithoutTheFile() {
        showCardWindow()

        for (words in listOf("Clara Berg", "CC BY-SA 4.0")) {
            val credit = hasText(words, substring = true) or hasContentDescription(words, substring = true)
            composeRule.onAllNodes(credit).assertCountEquals(1)
            composeRule.onNodeWithTag(TrailPhotoTestTags.TRAIL_PLACE_PHOTO_CREDIT)
                .assertHasClickAction().assert(credit)
        }
    }

    @Test
    fun theCreditOpensThePhotosPageOnCommons() {
        showCardWindow()

        composeRule.onNodeWithTag(TrailPhotoTestTags.TRAIL_PLACE_PHOTO_CREDIT).performClick()

        val opened = shadowOf(application).nextStartedActivity
        assertThat(opened.action).isEqualTo(Intent.ACTION_VIEW)
        assertThat(opened.dataString).isEqualTo(COMMONS_PAGE)
    }

    private fun showCardWindow() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                TrailPlaceCardDialog(
                    card = photoCard(),
                    distanceUnit = DistanceUnit.METRIC,
                    onShare = { _, _ -> },
                    onAction = {}
                )
            }
        }
    }

    private fun photoCard() = TrailPlaceCardState(
        isDroppedPin = false,
        waypointId = null,
        role = null,
        title = "",
        nameForStop = "Photo",
        distanceAlongRouteMeters = null,
        coordinate = GeoCoordinate(47.7175, 12.828),
        address = null,
        preferredLegEnds = null,
        photo = TrailPlaceCardPhoto(
            photoId = "commons-91101",
            filePath = null,
            capturedAtEpochMillis = 0L,
            credit = CommonsPhotoCredit(
                author = "Clara Berg",
                license = CommonsPhotoLicense(
                    name = "CC BY-SA 4.0",
                    url = "https://creativecommons.org/licenses/by-sa/4.0/",
                    sourceUrl = COMMONS_PAGE
                )
            )
        )
    )

    private companion object {
        const val COMMONS_PAGE = "https://commons.wikimedia.org/wiki/File:Thumsee_shore.jpg"
    }
}
