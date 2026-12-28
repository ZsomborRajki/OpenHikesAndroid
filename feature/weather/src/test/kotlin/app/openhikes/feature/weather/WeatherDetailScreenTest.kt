package app.openhikes.feature.weather

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PlaceForecastState
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.StoredWeatherReading
import app.openhikes.core.model.TemperatureUnit
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WeatherAlertSeverity
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherCredit
import app.openhikes.core.model.WeatherPlaceDescription
import app.openhikes.core.model.WeatherRefreshStatus
import app.openhikes.core.model.WeatherSnapshot
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.WeatherTestFixtures
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWeatherRepository
import app.openhikes.core.ui.format.WeatherForecastClock
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.flow.flow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WeatherDetailScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val juneau = GeoCoordinate(latitude = 58.3019, longitude = -134.4197)

    @Test
    fun roadMilesGiveTheWindInMilesAnHourInAUkForecast() {
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val snapshot = WeatherTestFixtures.snapshot(nowEpochMillis = now)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WeatherDetailScreen(
                    uiState = WeatherDetailUiState(
                        badgeState = WeatherBadgeState.Reading(snapshot, WeatherSubject.Me(juneau)),
                        units = RegionalUnits(distance = DistanceUnit.IMPERIAL),
                        nowEpochMillis = now
                    ),
                    onClose = {},
                    onRetry = {},
                    onOpenUrl = {},
                    locale = Locale.UK
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_WIND)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("mph", substring = true)
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_CONDITIONS)
            .assertTextContains("12°", substring = true)
    }

    @Test
    fun talkBackHearsAChangedTownOnceAndNotForOtherUpdatesOrRotation() {
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val trail = WeatherSubject.Trail(WeatherTestFixtures.THUMSEE_COORDINATE, HikeId("h1"), "Thumsee Loop")
        fun sheet(town: String?, temperatureCelsius: Double = 12.0) = WeatherDetailUiState(
            badgeState = WeatherBadgeState.Reading(
                WeatherTestFixtures.snapshot(nowEpochMillis = now, temperatureCelsius = temperatureCelsius),
                trail
            ),
            resolvedCityName = town,
            nowEpochMillis = now
        )
        var uiState by mutableStateOf(sheet(town = "Bad Reichenhall"))
        // The announcement is held for a while; the test moves the clock itself.
        composeRule.mainClock.autoAdvance = false
        val restoration = StateRestorationTester(composeRule)
        restoration.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WeatherDetailScreen(uiState = uiState, onClose = {}, onRetry = {}, onOpenUrl = {})
            }
        }
        fun settle() {
            composeRule.waitForIdle()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
        }
        fun show(next: WeatherDetailUiState) {
            uiState = next
            settle()
        }
        fun announcement(): String? {
            val config = composeRule
                .onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_TOWN_ANNOUNCEMENT, useUnmergedTree = true)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()
                .config
            // Words only while an announcement is held: an empty description would still make the
            // region a silent stop of its own for TalkBack.
            assertThat(config.getOrNull(SemanticsProperties.Text)).isNull()
            return config.getOrNull(SemanticsProperties.ContentDescription)?.also {
                assertThat(it.joinToString()).isNotEmpty()
            }?.joinToString()
        }
        settle()

        // The town the sheet opened with is not news.
        assertThat(announcement()).isNull()
        // The forecast moved: the trail's title stands in while the next town is looked up, unspoken.
        show(sheet(town = null, temperatureCelsius = 4.0))
        assertThat(announcement()).isNull()
        assertThat(composeRule.onAllNodesWithText("Thumsee Loop").fetchSemanticsNodes()).isNotEmpty()
        show(sheet(town = "Piding", temperatureCelsius = 4.0))
        assertThat(announcement()).isEqualTo("Conditions in Piding")

        // Later readings for the same town leave what is being said alone.
        show(sheet(town = "Piding", temperatureCelsius = 5.0))
        assertThat(announcement()).isEqualTo("Conditions in Piding")
        // Once heard, the region falls silent again rather than repeating the header as a stop.
        composeRule.mainClock.advanceTimeBy(TOWN_ANNOUNCEMENT_HOLD_MILLIS)
        settle()
        assertThat(announcement()).isNull()

        // Rotation repeats nothing.
        show(sheet(town = "Piding", temperatureCelsius = 5.0))
        restoration.emulateSavedInstanceStateRestore()
        settle()
        assertThat(announcement()).isNull()
        show(sheet(town = null, temperatureCelsius = 5.0))
        show(sheet(town = "Piding", temperatureCelsius = 6.0))
        assertThat(announcement()).isNull()

        show(sheet(town = "Bad Reichenhall", temperatureCelsius = 7.0))
        assertThat(announcement()).isEqualTo("Conditions in Bad Reichenhall")
    }

    @Test
    fun rendersConditionsWarningsHoursSevenDaysFactsAndTheProvidersCredit() {
        val openedUrls = mutableListOf<String>()
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val snapshot = WeatherTestFixtures.snapshot(nowEpochMillis = now, alerts = sampleActiveAlerts())
        val trail = WeatherSubject.Trail(WeatherTestFixtures.THUMSEE_COORDINATE, HikeId("h1"), "Thumsee Loop")

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WeatherDetailScreen(
                    uiState = WeatherDetailUiState(
                        badgeState = WeatherBadgeState.Reading(snapshot, trail),
                        resolvedCityName = "Bad Reichenhall",
                        forecastTimeZoneId = WeatherTestFixtures.BERLIN_ZONE,
                        units = RegionalUnits(),
                        nowEpochMillis = now
                    ),
                    onClose = {},
                    onRetry = {},
                    onOpenUrl = { openedUrls.add(it) },
                    locale = Locale.US,
                    readerZoneId = ZoneId.of(WeatherTestFixtures.BERLIN_ZONE)
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_CONDITIONS).assertIsDisplayed()
        composeRule.onNodeWithText("Bad Reichenhall").assertIsDisplayed()
        composeRule.onNodeWithText("Thumsee Loop").assertIsDisplayed()
        composeRule.onNodeWithText("Feels like", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_REFRESH_STATUS).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_RETRY).assertDoesNotExist()

        // Warnings come before the conditions, worst first, and their link opens the authority's page.
        composeRule.onAllNodesWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERT).assertCountEquals(2)
        val lastWarning = composeRule.onAllNodesWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERT)[1]
            .getUnclippedBoundsInRoot()
        val conditions = composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_CONDITIONS)
            .getUnclippedBoundsInRoot()
        assertThat(lastWarning.bottom).isAtMost(conditions.top)
        composeRule.onAllNodesWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERT)[0].performScrollTo().performClick()
        assertThat(openedUrls).containsExactly("https://example.org/storm")

        // Hourly strip, 7 daily rows, wind, sun, visibility, daylight, and the provider's links at the end.
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_HOURLY).performScrollTo().assertIsDisplayed()
        composeRule.onAllNodesWithTag(OpenHikesTestTags.WEATHER_DETAIL_DAY).assertCountEquals(7)
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_WIND).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_UV)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("UV index", ignoreCase = true)
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_VISIBILITY)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("km", substring = true)
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_DAYLIGHT)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Light remaining")
            .assertTextContains("Sunrise", substring = true)
            .assertTextContains("Sunset", substring = true)
            .assertTextContains("Light until", substring = true)
        openedUrls.clear()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_ATTRIBUTION).performScrollTo().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_LEGAL_LINK).performScrollTo().performClick()
        assertThat(openedUrls).containsExactly(WeatherCredit.WEBSITE_URL, WeatherCredit.LICENSE_URL).inOrder()
    }

    private fun sampleActiveAlerts(): WeatherAlerts.Active = WeatherAlerts.Active(
        listOf(
            WeatherAlertSummary(
                id = "a-mod",
                summary = "Mountain Wind Advisory",
                severity = WeatherAlertSeverity.MODERATE,
                detailsUrl = "https://example.org/wind",
                source = "Alpine Met"
            ),
            WeatherAlertSummary(
                id = "a-ext",
                summary = "Severe Thunderstorm Warning",
                severity = WeatherAlertSeverity.EXTREME,
                detailsUrl = "https://example.org/storm",
                source = "National Met"
            )
        )
    )

    @Test
    fun warningsNameTheirThreatLevelDropOnceEndedAndAnUncheckedReadingSaysSo() {
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val ended = WeatherTestFixtures.severeAlert(id = "ended", summary = "Flood Watch", endsAtEpochMillis = now)
        val standing = WeatherTestFixtures.severeAlert(
            id = "standing",
            summary = "Winter Storm Warning",
            source = "NWS Juneau AK",
            endsAtEpochMillis = now + 3_600_000L
        )
        val capturedAt = now - 600_000L
        var snapshot by mutableStateOf(
            WeatherTestFixtures.snapshot(
                nowEpochMillis = now,
                capturedAtEpochMillis = capturedAt,
                alerts = WeatherAlerts.Active(listOf(ended, standing))
            )
        )
        showJuneauSheet({ now }) { snapshot }

        composeRule.onAllNodesWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERT).assertCountEquals(1)
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERT)
            .performScrollTo()
            .assertTextContains("Winter Storm Warning")
            .assertTextContains("Severe threat")
            .assertTextContains("Issued by NWS Juneau AK")
        composeRule.onNodeWithText("Flood Watch").assertDoesNotExist()

        // Every warning ended since the reading: nobody has looked for new ones, so it is not "None".
        snapshot = WeatherTestFixtures.snapshot(
            nowEpochMillis = now,
            capturedAtEpochMillis = capturedAt,
            alerts = WeatherAlerts.Active(listOf(ended))
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERT).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERTS_NOT_CHECKED)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERTS_CLEAR).assertDoesNotExist()

        // Ended by this phone's clock already when NWS listed it as standing: the clock is wrong.
        snapshot = WeatherTestFixtures.snapshot(nowEpochMillis = now, alerts = WeatherAlerts.Active(listOf(ended)))
        composeRule.onNodeWithText("Flood Watch").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERTS_CLEAR).assertDoesNotExist()

        // The warning check failed: neither clear nor unwatched.
        snapshot = WeatherTestFixtures.snapshot(nowEpochMillis = now, alerts = null)
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERTS_NOT_CHECKED)
            .performScrollTo()
            .assertTextContains("Couldn’t check")
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERTS_CLEAR).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERTS_UNAVAILABLE).assertDoesNotExist()
    }

    @Test
    fun aFreshForecastShowsTheAgeOfAStaleWarningCheckUntilRechecked() {
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val warning = WeatherTestFixtures.severeAlert("storm", endsAtEpochMillis = now + Duration.ofHours(1).toMillis())
        val alerts = WeatherAlerts.Active(listOf(warning))
        val fresh = WeatherTestFixtures.snapshot(nowEpochMillis = now, alerts = null)
        fun carried(age: Duration): WeatherSnapshot {
            val previous = WeatherTestFixtures.snapshot(nowEpochMillis = now - age.toMillis(), alerts = alerts)
            return fresh.keepingStandingAlertsOf(StoredWeatherReading(previous, WeatherSubject.Me(juneau)), juneau, now)
        }

        var snapshot by mutableStateOf(carried(Duration.ofMinutes(5)))
        showJuneauSheet({ now }) { snapshot }
        val age = composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_WARNING_CHECK_AGE)
        val alert = composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERT)
        alert.assertTextContains(warning.summary)
        age.assertDoesNotExist()

        snapshot = carried(Duration.ofHours(2))
        age.assertIsDisplayed().assertTextContains("Warnings last checked 2 hours ago")
        alert.assertTextContains(warning.summary)
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_REFRESH_STATUS).assertDoesNotExist()

        snapshot = fresh.withCheckedAlerts(alerts, juneau)
        age.assertDoesNotExist()
        alert.assertTextContains(warning.summary)
    }

    @Test
    fun theCheckAgeDisappearsWhenTheLastStandingWarningExpires() {
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val end = now + Duration.ofMinutes(1).toMillis()
        val warning = WeatherTestFixtures.severeAlert("storm", endsAtEpochMillis = end)
        val snapshot = WeatherTestFixtures.snapshot(alerts = null).withCheckedAlerts(
            WeatherAlerts.Active(listOf(warning)),
            juneau,
            checkedAtEpochMillis = now - Duration.ofHours(2).toMillis()
        )
        var time by mutableStateOf(now)
        showJuneauSheet({ time }) { snapshot }
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_WARNING_CHECK_AGE).assertIsDisplayed()

        time = end
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERT).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_WARNING_CHECK_AGE).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERTS_NOT_CHECKED).assertExists()
    }

    private fun showJuneauSheet(now: () -> Long, snapshot: () -> WeatherSnapshot) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WeatherDetailScreen(
                    uiState = WeatherDetailUiState(
                        badgeState = WeatherBadgeState.Reading(snapshot(), WeatherSubject.Me(juneau)),
                        forecastTimeZoneId = "America/Juneau",
                        units = RegionalUnits(DistanceUnit.IMPERIAL, TemperatureUnit.FAHRENHEIT),
                        nowEpochMillis = now()
                    ),
                    onClose = {},
                    onRetry = {},
                    onOpenUrl = {},
                    locale = Locale.US,
                    readerZoneId = ZoneId.of("America/Juneau")
                )
            }
        }
    }

    @Test
    fun arcticDayOmitsDaylightCardAndUnavailableShowsRetryNotice() {
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val arcticSnapshot = WeatherTestFixtures.snapshot(
            nowEpochMillis = now,
            includeDaylightTimes = false,
            alerts = WeatherAlerts.Unavailable
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WeatherDetailScreen(
                    uiState = WeatherDetailUiState(
                        badgeState = WeatherBadgeState.Reading(
                            arcticSnapshot,
                            WeatherSubject.Place(WeatherTestFixtures.THUMSEE_COORDINATE, "Tromsø")
                        ),
                        forecastTimeZoneId = "Europe/Oslo",
                        units = RegionalUnits(),
                        nowEpochMillis = now
                    ),
                    onClose = {},
                    onRetry = {},
                    onOpenUrl = {},
                    locale = Locale.US,
                    readerZoneId = ZoneId.of("Europe/Oslo")
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_DAYLIGHT).assertDoesNotExist()
        composeRule.onNodeWithTag(
            OpenHikesTestTags.WEATHER_DETAIL_ALERTS_UNAVAILABLE
        ).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun aWarningIsShownWithItsLinkWhileThereIsNoForecast() {
        val opened = mutableListOf<String>()
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WeatherDetailScreen(
                    uiState = WeatherDetailUiState(
                        badgeState = WeatherBadgeState.Unavailable(
                            WeatherSubject.Place(WeatherTestFixtures.BUDAPEST_COORDINATE, "")
                        ),
                        nowEpochMillis = WeatherTestFixtures.DEFAULT_NOW_MILLIS,
                        warningWithoutForecast = WeatherTestFixtures.severeAlert("storm-1")
                    ),
                    onClose = {},
                    onRetry = {},
                    onOpenUrl = { opened += it }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_UNAVAILABLE).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERT).assertIsDisplayed().performClick()
        assertThat(opened).containsExactly(WeatherTestFixtures.severeAlert("storm-1").detailsUrl)
    }

    @Test
    fun liveBadgeForAPlaceOffersAutomaticAndManualRetry() {
        val place = WeatherSubject.Place(WeatherTestFixtures.BUDAPEST_COORDINATE, "Budapest")
        val weatherRepo = FakeWeatherRepository(WeatherBadgeState.Unavailable(place))
        val viewModel = WeatherDetailViewModel(
            weatherRepository = weatherRepo,
            userSettingsRepository = FakeUserSettingsRepository(),
            clock = TestClock(WeatherTestFixtures.DEFAULT_NOW_MILLIS)
        )
        var closes = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WeatherDetailRoute(onClose = { closes += 1 }, viewModel = viewModel)
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_UNAVAILABLE).assertIsDisplayed()
        composeRule.onNodeWithText("It will try again automatically.", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_RETRY).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_DONE).performClick()
        assertThat(weatherRepo.refreshCalls).isEqualTo(1)
        assertThat(closes).isEqualTo(1)
    }

    @Test
    fun uncachedPlaceNeedsATapAfterReconnectingAndRespectsMeteredDataSaver() {
        val place = WeatherSubject.Place(WeatherTestFixtures.BUDAPEST_COORDINATE, "Budapest")
        var network = TileNetworkConditions(isOnline = false)
        val weatherRepo = FakeWeatherRepository().apply {
            placeForecastAnswer = {
                if (TileNetworkPolicyEvaluator.evaluate(TileNetworkPurpose.INTERACTIVE, network).isAllowed) {
                    PlaceForecastState(WeatherBadgeState.Reading(WeatherTestFixtures.snapshot(), it))
                } else {
                    PlaceForecastState(WeatherBadgeState.Unavailable(it), WeatherRefreshStatus.FAILED)
                }
            }
        }
        val viewModel = PlaceWeatherDetailViewModel(
            savedState = SavedStateHandle(),
            place = place,
            weatherRepository = weatherRepo,
            userSettingsRepository = FakeUserSettingsRepository(),
            clock = TestClock(WeatherTestFixtures.DEFAULT_NOW_MILLIS)
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                PlaceWeatherDetailRoute(place = place, onClose = {}, viewModel = viewModel)
            }
        }

        val suggestion = composeRule.onNodeWithText(
            "OpenHikes couldn’t reach Open-Meteo. Check your connection and try again."
        )
        suggestion.assertIsDisplayed()
        network = TileNetworkConditions(isMetered = true, isDataSaverEnabled = true)
        composeRule.onNodeWithText("Try Again").performClick()
        suggestion.assertIsDisplayed()
        assertThat(weatherRepo.placeForecastRequests).containsExactly(place, place)

        network = network.copy(isMetered = false)
        suggestion.assertIsDisplayed()
        composeRule.onNodeWithText("Try Again").performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_CONDITIONS).assertIsDisplayed()
        suggestion.assertDoesNotExist()
        assertThat(weatherRepo.placeForecastRequests).containsExactly(place, place, place)
        assertThat(weatherRepo.refreshCalls).isEqualTo(0)
    }

    @Test
    fun staleCachedPlaceForecastShowsAgeAndRecoversOnSameScreenAfterFailedRefresh() {
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val place = WeatherSubject.Place(WeatherTestFixtures.BUDAPEST_COORDINATE, "Budapest")
        var online = false
        val weatherRepo = toggleableStalePlaceRepository(now) { online }
        val viewModel = PlaceWeatherDetailViewModel(
            savedState = SavedStateHandle(),
            place = place,
            weatherRepository = weatherRepo,
            userSettingsRepository = FakeUserSettingsRepository(UserSettings()),
            clock = TestClock(Instant.ofEpochMilli(now))
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                PlaceWeatherDetailRoute(place = place, onClose = {}, viewModel = viewModel)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_CONDITIONS)
            .assertIsDisplayed()
            .assertTextContains("12°", substring = true)
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_REFRESH_STATUS)
            .assertIsDisplayed()
            .assertTextContains("45 minutes", substring = true)
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_RETRY)
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)

        online = true
        weatherRepo.placeDescription = WeatherPlaceDescription(cityName = "Budapest V.")
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_RETRY)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_CONDITIONS)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("22°", substring = true)
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_REFRESH_STATUS).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_RETRY).assertDoesNotExist()
        assertThat(weatherRepo.placeForecastRequests).containsExactly(place, place)
    }

    private fun toggleableStalePlaceRepository(now: Long, isOnline: () -> Boolean): FakeWeatherRepository {
        val staleSnapshot = WeatherTestFixtures.snapshot(
            nowEpochMillis = now,
            capturedAtEpochMillis = now - Duration.ofMinutes(45).toMillis(),
            temperatureCelsius = 12.0
        )
        val freshSnapshot = WeatherTestFixtures.snapshot(
            nowEpochMillis = now,
            capturedAtEpochMillis = now,
            temperatureCelsius = 22.0
        )
        return FakeWeatherRepository().apply {
            placeForecastFlow = { requested ->
                flow {
                    val cachedReading = WeatherBadgeState.Reading(staleSnapshot, requested)
                    emit(PlaceForecastState(cachedReading, WeatherRefreshStatus.REFRESHING))
                    if (isOnline()) {
                        emit(
                            PlaceForecastState(
                                badgeState = WeatherBadgeState.Reading(freshSnapshot, requested),
                                refreshStatus = WeatherRefreshStatus.IDLE
                            )
                        )
                    } else {
                        emit(PlaceForecastState(cachedReading, WeatherRefreshStatus.FAILED))
                    }
                }
            }
        }
    }

    @Test
    fun staleCachedReadingOffersAccessibleRefreshActionAtLargeFontScale() {
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val staleSnapshot = WeatherTestFixtures.snapshot(
            nowEpochMillis = now,
            capturedAtEpochMillis = now - Duration.ofMinutes(45).toMillis()
        )
        var retries = 0

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                OpenHikesTheme(dynamicColor = false) {
                    WeatherDetailScreen(
                        uiState = WeatherDetailUiState(
                            badgeState = WeatherBadgeState.Reading(
                                staleSnapshot,
                                WeatherSubject.Place(WeatherTestFixtures.BUDAPEST_COORDINATE, "Budapest")
                            ),
                            forecastTimeZoneId = "Europe/Budapest",
                            units = RegionalUnits(),
                            nowEpochMillis = now,
                            refreshStatus = WeatherRefreshStatus.IDLE
                        ),
                        onClose = {},
                        onRetry = { retries += 1 },
                        onOpenUrl = {},
                        locale = Locale.US,
                        readerZoneId = ZoneId.of("Europe/Budapest")
                    )
                }
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_REFRESH_STATUS)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("45 minutes", substring = true)
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_RETRY)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .performClick()
        assertThat(retries).isEqualTo(1)
    }

    @Test
    fun searchedPlaceUsesDestinationTimeZoneAroundMidnightWhenGeocoderZoneIsNull() {
        // Captured Sun 23:50 in Tokyo (Sun 07:50 in LA); viewed Mon 00:30 in Tokyo (Sun 08:30 in LA).
        val capturedAt = Instant.parse("2025-06-15T14:50:00Z")
        val now = Instant.parse("2025-06-15T15:30:00Z")
        val tokyoZone = ZoneId.of("Asia/Tokyo")
        val losAngelesZone = ZoneId.of("America/Los_Angeles")
        val tokyo = WeatherSubject.Place(GeoCoordinate(latitude = 35.6762, longitude = 139.6503), "Tokyo")
        val snapshot = WeatherTestFixtures.snapshot(
            nowEpochMillis = capturedAt.toEpochMilli(),
            capturedAtEpochMillis = capturedAt.toEpochMilli(),
            zoneIdString = tokyoZone.id
        )
        val weatherRepo = FakeWeatherRepository().apply {
            placeForecastAnswer = { PlaceForecastState(WeatherBadgeState.Reading(snapshot, it)) }
            // Production Android Geocoder supplies a locality with a null time zone.
            placeDescription = WeatherPlaceDescription(cityName = "Shinjuku")
        }
        val viewModel = PlaceWeatherDetailViewModel(
            savedState = SavedStateHandle(),
            place = tokyo,
            weatherRepository = weatherRepo,
            userSettingsRepository = FakeUserSettingsRepository(UserSettings()),
            clock = TestClock(now)
        )

        composeRule.setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            OpenHikesTheme(dynamicColor = false) {
                WeatherDetailScreen(
                    uiState = uiState,
                    onClose = {},
                    onRetry = viewModel::onRetry,
                    onOpenUrl = {},
                    locale = Locale.US,
                    readerZoneId = losAngelesZone
                )
            }
        }
        composeRule.waitForIdle()

        // Tokyo's Sunday ended at Tokyo midnight, leaving Mon (Today) through Sat.
        composeRule.onNodeWithText("Shinjuku").assertIsDisplayed()
        assertTokyoMidnightForecastTimes(snapshot = snapshot, tokyoZone = tokyoZone, readerZone = losAngelesZone)
    }

    private fun assertTokyoMidnightForecastTimes(snapshot: WeatherSnapshot, tokyoZone: ZoneId, readerZone: ZoneId) {
        val dayNodes = composeRule.onAllNodesWithTag(OpenHikesTestTags.WEATHER_DETAIL_DAY)
        dayNodes.assertCountEquals(6)
        dayNodes[0].assertContentDescriptionEquals("Today")
        dayNodes[1].assertContentDescriptionEquals("Tuesday")
        dayNodes[2].assertContentDescriptionEquals("Wednesday")

        // Hourly strip uses Tokyo's clock (Now = 00:00, 1 AM, 2 AM), not Los Angeles (8 AM..6 PM).
        val hourlyStrip = composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_HOURLY)
        hourlyStrip.performScrollTo().assertIsDisplayed()
        hourlyStrip.onChildren()[0].assertContentDescriptionEquals("Now")
        hourlyStrip.onChildren()[1].assertContentDescriptionEquals("1 AM")
        hourlyStrip.onChildren()[2].assertContentDescriptionEquals("2 AM")
        composeRule.onNodeWithContentDescription("12 PM").assertDoesNotExist()

        // Daylight card uses Tokyo's clock (6:00 AM / 8:00 PM), not Los Angeles (2:00 PM / 4:00 AM).
        val tokyoClock = WeatherForecastClock(forecastZoneId = tokyoZone, locale = Locale.US, readerZoneId = readerZone)
        val monday = snapshot.days[1]
        val expectedSunrise = tokyoClock.formatTime(requireNotNull(monday.sunriseEpochMillis))
        val expectedSunset = tokyoClock.formatTime(requireNotNull(monday.sunsetEpochMillis))
        assertThat(expectedSunrise.replace('\u202F', ' ')).isEqualTo("6:00 AM")
        assertThat(expectedSunset.replace('\u202F', ' ')).isEqualTo("8:00 PM")

        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_DAYLIGHT)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Sunrise $expectedSunrise", substring = true)
            .assertTextContains("Sunset $expectedSunset", substring = true)
    }

    @Test
    fun screenFallsBackToSnapshotZoneWhenUiStateZoneIsNull() {
        val now = Instant.parse("2025-06-15T15:30:00Z")
        val tokyoZone = ZoneId.of("Asia/Tokyo")
        val losAngelesZone = ZoneId.of("America/Los_Angeles")
        val tokyo = WeatherSubject.Place(GeoCoordinate(latitude = 35.6762, longitude = 139.6503), "Tokyo")
        val snapshot = WeatherTestFixtures.snapshot(
            nowEpochMillis = now.toEpochMilli(),
            zoneIdString = tokyoZone.id
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WeatherDetailScreen(
                    uiState = WeatherDetailUiState(
                        badgeState = WeatherBadgeState.Reading(snapshot, tokyo),
                        forecastTimeZoneId = null,
                        units = RegionalUnits(),
                        nowEpochMillis = now.toEpochMilli()
                    ),
                    onClose = {},
                    onRetry = {},
                    onOpenUrl = {},
                    locale = Locale.US,
                    readerZoneId = losAngelesZone
                )
            }
        }

        val dayNodes = composeRule.onAllNodesWithTag(OpenHikesTestTags.WEATHER_DETAIL_DAY)
        dayNodes.assertCountEquals(7)
        dayNodes[0].assertContentDescriptionEquals("Today")
        dayNodes[1].assertContentDescriptionEquals("Tuesday")
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_HOURLY).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithContentDescription("1 AM").assertIsDisplayed()
    }

    @Test
    fun fallsBackToReaderZoneWhenNeitherUiStateNorSnapshotProvidesZone() {
        val now = Instant.parse("2025-06-15T15:30:00Z")
        val tokyoZone = ZoneId.of("Asia/Tokyo")
        val losAngelesZone = ZoneId.of("America/Los_Angeles")
        val tokyo = WeatherSubject.Place(GeoCoordinate(latitude = 35.6762, longitude = 139.6503), "Tokyo")
        val snapshotWithoutZone = WeatherTestFixtures.snapshot(
            nowEpochMillis = now.toEpochMilli(),
            zoneIdString = tokyoZone.id
        ).copy(forecastTimeZoneId = null)

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WeatherDetailScreen(
                    uiState = WeatherDetailUiState(
                        badgeState = WeatherBadgeState.Reading(snapshotWithoutZone, tokyo),
                        forecastTimeZoneId = null,
                        units = RegionalUnits(),
                        nowEpochMillis = now.toEpochMilli()
                    ),
                    onClose = {},
                    onRetry = {},
                    onOpenUrl = {},
                    locale = Locale.US,
                    readerZoneId = losAngelesZone
                )
            }
        }

        // With neither place description nor snapshot providing a zone, readerZoneId is preserved.
        val hourlyStrip = composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_HOURLY)
        hourlyStrip.performScrollTo().assertIsDisplayed()
        hourlyStrip.onChildren()[0].assertContentDescriptionEquals("Now")
        hourlyStrip.onChildren()[1].assertContentDescriptionEquals("9 AM")
        composeRule.onNodeWithContentDescription("1 AM").assertDoesNotExist()
    }
}
