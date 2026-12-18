package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OfflineBasemapPolicyTest {
    private val liberty = MapStyleCatalog.openFreeMap
    private val osm = MapStyleCatalog.openStreetMapRaster

    @Test
    fun coldOfflineLaunchWithLibertyOffersTheDownloadedMapOnlyWhereItCoversTheView() {
        val inView = decide(liberty, coverage = DownloadedBasemapCoverage.IN_VIEW)
        assertThat(inView.displayedStyleId).isEqualTo(MapStyleId.OPENFREEMAP)
        assertThat(inView.notice).isEqualTo(MapBasemapNotice.OfferDownloadedMap(MapStyleId.OPENFREEMAP))

        assertThat(decide(liberty, coverage = DownloadedBasemapCoverage.ELSEWHERE).notice).isNull()
        assertThat(decide(liberty, coverage = DownloadedBasemapCoverage.NONE).notice).isNull()
    }

    @Test
    fun aRasterStyleNeverDrawnOfflineIsAColdMissToo() {
        val decision = decide(osm, coverage = DownloadedBasemapCoverage.IN_VIEW)
        assertThat(decision.notice).isEqualTo(MapBasemapNotice.OfferDownloadedMap(MapStyleId.OSM_RASTER))
    }

    @Test
    fun aStyleAlreadyDrawnThisSessionStaysWarmOfflineAndOffersNothing() {
        val warm = MapBasemapSession(loadedRemoteStyleIds = setOf(MapStyleId.OPENFREEMAP))
        val decision = decide(liberty, coverage = DownloadedBasemapCoverage.IN_VIEW, session = warm)
        assertThat(decision).isEqualTo(MapBasemapDecision(chosenStyleId = MapStyleId.OPENFREEMAP))
    }

    @Test
    fun aStyleWithTilesKeptUnderTheCameraDrawsAndOffersNothing() {
        val thunderforest = MapStyleCatalog.thunderforestOutdoors
        val kept = MapBasemapSession(keptStyleIds = setOf(MapStyleId.THUNDERFOREST_OUTDOORS))

        assertThat(
            OfflineBasemapPolicy.isColdMiss(thunderforest, allowsRemoteRequests = false, kept, keptTilesInView = true)
        ).isFalse()
        assertThat(
            decide(thunderforest, coverage = DownloadedBasemapCoverage.IN_VIEW, session = kept, keptTilesInView = true)
        ).isEqualTo(MapBasemapDecision(chosenStyleId = MapStyleId.THUNDERFOREST_OUTDOORS))
    }

    @Test
    fun tilesKeptElsewhereLeaveTheDownloadedMapOfferedAndStandingIn() {
        val thunderforest = MapStyleCatalog.thunderforestOutdoors
        val keptElsewhere = MapBasemapSession(keptStyleIds = setOf(MapStyleId.THUNDERFOREST_OUTDOORS))

        assertThat(OfflineBasemapPolicy.isColdMiss(thunderforest, allowsRemoteRequests = false, keptElsewhere))
            .isTrue()
        assertThat(decide(thunderforest, coverage = DownloadedBasemapCoverage.IN_VIEW, session = keptElsewhere).notice)
            .isEqualTo(MapBasemapNotice.OfferDownloadedMap(MapStyleId.THUNDERFOREST_OUTDOORS))
        val tookOffer = keptElsewhere.copy(downloadedMapStyleIds = setOf(MapStyleId.THUNDERFOREST_OUTDOORS))
        assertThat(
            decide(thunderforest, coverage = DownloadedBasemapCoverage.IN_VIEW, session = tookOffer).displayedStyleId
        ).isEqualTo(OfflineBasemapPolicy.DOWNLOADED_MAP_STYLE_ID)
    }

    @Test
    fun switchingToAnotherRemoteStyleAfterGoingOfflineIsColdEvenThoughTheFirstWasWarm() {
        val warmLiberty = MapBasemapSession(loadedRemoteStyleIds = setOf(MapStyleId.OPENFREEMAP))
        val decision = decide(osm, coverage = DownloadedBasemapCoverage.IN_VIEW, session = warmLiberty)
        assertThat(decision.notice).isEqualTo(MapBasemapNotice.OfferDownloadedMap(MapStyleId.OSM_RASTER))
    }

    @Test
    fun takingTheOfferDrawsTheDownloadedMapWithoutAskingAgainAndKeepsTheChosenStyle() {
        val took = MapBasemapSession(downloadedMapStyleIds = setOf(MapStyleId.OPENFREEMAP))
        val inView = decide(liberty, coverage = DownloadedBasemapCoverage.IN_VIEW, session = took)
        assertThat(inView.chosenStyleId).isEqualTo(MapStyleId.OPENFREEMAP)
        assertThat(inView.displayedStyleId).isEqualTo(MapStyleId.OPENHIKES)
        assertThat(inView.showsDownloadedMapInstead).isTrue()
        assertThat(inView.notice).isNull()

        // Panning past the border keeps the same map rather than swapping it back.
        val elsewhere = decide(liberty, coverage = DownloadedBasemapCoverage.ELSEWHERE, session = took)
        assertThat(elsewhere.displayedStyleId).isEqualTo(MapStyleId.OPENHIKES)

        // A downloaded map removed meanwhile leaves nothing to stand in.
        val none = decide(liberty, coverage = DownloadedBasemapCoverage.NONE, session = took)
        assertThat(none.displayedStyleId).isEqualTo(MapStyleId.OPENFREEMAP)
    }

    @Test
    fun theChosenStyleComesBackByItselfWhenItCanDrawAgain() {
        val took = MapBasemapSession(downloadedMapStyleIds = setOf(MapStyleId.OPENFREEMAP))
        val online = decide(liberty, online = true, coverage = DownloadedBasemapCoverage.IN_VIEW, session = took)
        assertThat(online).isEqualTo(MapBasemapDecision(chosenStyleId = MapStyleId.OPENFREEMAP))

        // Drawn once online, it stays warm when the connection drops again: no offer, no swap.
        val warm = took.copy(loadedRemoteStyleIds = setOf(MapStyleId.OPENFREEMAP))
        val offlineAgain = decide(liberty, coverage = DownloadedBasemapCoverage.IN_VIEW, session = warm)
        assertThat(offlineAgain).isEqualTo(MapBasemapDecision(chosenStyleId = MapStyleId.OPENFREEMAP))
    }

    @Test
    fun aDismissedOfferStaysDismissedForThatStyleOnly() {
        val dismissed = MapBasemapSession(
            dismissedNotices = setOf(MapBasemapNotice.OfferDownloadedMap(MapStyleId.OPENFREEMAP))
        )
        assertThat(decide(liberty, coverage = DownloadedBasemapCoverage.IN_VIEW, session = dismissed).notice).isNull()
        assertThat(decide(osm, coverage = DownloadedBasemapCoverage.IN_VIEW, session = dismissed).notice)
            .isEqualTo(MapBasemapNotice.OfferDownloadedMap(MapStyleId.OSM_RASTER))
    }

    @Test
    fun anUnreadableDownloadListIsExplainedOnlyWhenTheMapNeedsTheDownloads() {
        val unreadable = DownloadedBasemapCoverage.UNREADABLE
        assertThat(decide(MapStyleCatalog.openHikes, coverage = unreadable).notice)
            .isEqualTo(MapBasemapNotice.DownloadsUnreadable)
        assertThat(decide(liberty, coverage = unreadable).notice).isEqualTo(MapBasemapNotice.DownloadsUnreadable)

        // Online, or with a warm style, the map draws without the downloads.
        assertThat(decide(MapStyleCatalog.openHikes, online = true, coverage = unreadable).notice).isNull()
        val warm = MapBasemapSession(loadedRemoteStyleIds = setOf(MapStyleId.OPENFREEMAP))
        assertThat(decide(liberty, coverage = unreadable, session = warm).notice).isNull()

        val dismissed = MapBasemapSession(dismissedNotices = setOf(MapBasemapNotice.DownloadsUnreadable))
        assertThat(decide(MapStyleCatalog.openHikes, coverage = unreadable, session = dismissed).notice).isNull()
    }

    @Test
    fun theOpenHikesMapOfflineNeedsNoNoticeWhetherOrNotAnythingIsDownloaded() {
        for (coverage in listOf(DownloadedBasemapCoverage.NONE, DownloadedBasemapCoverage.IN_VIEW)) {
            val decision = decide(MapStyleCatalog.openHikesTerrain, coverage = coverage)
            assertThat(decision).isEqualTo(MapBasemapDecision(chosenStyleId = MapStyleId.OPENHIKES_TERRAIN))
        }
    }

    @Test
    fun coverageFollowsOutlinesBoundsOpenableBasemapsAndUnreadableLists() {
        val center = GeoCoordinate(latitude = 47.5, longitude = 13.0)
        val elsewhere = GeoCoordinate(latitude = 40.0, longitude = -3.0)
        val outlined = country(id = "AT", outline = listOf(square(west = 9.5, south = 46.4, east = 17.2, north = 49.0)))
        val boundsOnly = country(id = "DE", outline = emptyList())
        val state = OfflineCountriesState(
            isPrepared = true,
            installed = mapOf("AT" to InstalledCountryRecord(outlined, installedAtEpochMillis = 1L))
        )

        assertThat(OfflineBasemapPolicy.coverage(state, center)).isEqualTo(DownloadedBasemapCoverage.IN_VIEW)
        assertThat(OfflineBasemapPolicy.coverage(state, elsewhere)).isEqualTo(DownloadedBasemapCoverage.ELSEWHERE)

        val unopenable = state.copy(unopenable = mapOf("AT" to setOf(OfflineFileRole.BASEMAP)))
        assertThat(OfflineBasemapPolicy.coverage(unopenable, center)).isEqualTo(DownloadedBasemapCoverage.NONE)

        val boundsState = OfflineCountriesState(
            isPrepared = true,
            installed = mapOf("DE" to InstalledCountryRecord(boundsOnly, installedAtEpochMillis = 1L))
        )
        assertThat(OfflineBasemapPolicy.coverage(boundsState, GeoCoordinate(latitude = 50.0, longitude = 10.0)))
            .isEqualTo(DownloadedBasemapCoverage.IN_VIEW)

        assertThat(OfflineBasemapPolicy.coverage(OfflineCountriesState(), center))
            .isEqualTo(DownloadedBasemapCoverage.NONE)
        val unreadable = state.copy(holdings = OfflineHoldingsState.UNREADABLE)
        assertThat(OfflineBasemapPolicy.coverage(unreadable, center)).isEqualTo(DownloadedBasemapCoverage.UNREADABLE)
    }

    private fun decide(
        style: MapStyle,
        online: Boolean = false,
        coverage: DownloadedBasemapCoverage,
        session: MapBasemapSession = MapBasemapSession(),
        keptTilesInView: Boolean = false
    ): MapBasemapDecision = OfflineBasemapPolicy.decide(
        chosenStyle = style,
        allowsRemoteRequests = online,
        coverage = coverage,
        session = session,
        keptTilesInView = keptTilesInView
    )

    private fun country(id: String, outline: List<List<List<Double>>>): OfflineCountry = OfflineCountry(
        id = id,
        build = "20261201",
        schema = 4,
        bounds = if (id == "AT") {
            OfflineBounds(west = 9.5, south = 46.4, east = 17.2, north = 49.0)
        } else {
            OfflineBounds(west = 5.8, south = 47.2, east = 15.1, north = 55.1)
        },
        outline = outline
    )

    private fun square(west: Double, south: Double, east: Double, north: Double): List<List<Double>> = listOf(
        listOf(west, south),
        listOf(east, south),
        listOf(east, north),
        listOf(west, north),
        listOf(west, south)
    )
}
