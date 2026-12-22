package app.openhikes.core.map

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import app.openhikes.core.data.OfflineTileArchiveSource
import app.openhikes.core.model.MapReliefStyle
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.VectorTileSource
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What makes the live map throw its sources away and load every tile on screen anew. */
@RunWith(RobolectricTestRunner::class)
class OpenHikesVectorSourceSpecTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val activeSource = MutableStateFlow<VectorTileSource?>(sourceOf("planet-20261118"))
    private val archives = Archives()
    private val missingRelief = MissingReliefTiles()
    private var isOnline by mutableStateOf(true)
    private var reliefStyle by mutableStateOf<MapReliefStyle?>(MapReliefStyle.LIGHT)
    private lateinit var sources: OpenHikesLiveSources
    private val spec get() = sources.spec

    @Before
    fun setUp() {
        composeRule.setContent {
            sources = rememberOpenHikesLiveSources(
                allowRemoteRequests = isOnline,
                offlineTileArchives = archives,
                activeSource = activeSource,
                drawsVector = true,
                reliefStyle = reliefStyle,
                missingReliefTiles = missingRelief
            )
        }
        composeRule.waitForIdle()
    }

    @Test
    fun losingAndRegainingTheConnectionAloneKeepsTheSources() {
        val online = spec

        connect(false)
        assertThat(spec).isEqualTo(online)

        connect(true)
        assertThat(spec).isEqualTo(online)
    }

    @Test
    fun aTileMissingWithoutAConnectionReplacesTheSourcesOnceItIsBack() {
        val online = spec
        connect(false)
        sources.missingTiles.run { note(asked()) }
        composeRule.waitForIdle()
        assertThat(spec).isEqualTo(online)

        connect(true)
        val recovered = spec
        assertThat(recovered).isNotEqualTo(online)

        // What was missing has been asked for again, so the next drop changes nothing.
        connect(false)
        connect(true)
        assertThat(spec).isEqualTo(recovered)
    }

    @Test
    fun aTileAskedForWithoutAConnectionAndAnsweredOnceItIsBackReplacesTheSourcesOnce() {
        connect(false)
        val beforeReturn = sources
        val asked = beforeReturn.missingTiles.asked()
        connect(true)
        assertThat(spec).isEqualTo(beforeReturn.spec)

        beforeReturn.missingTiles.note(asked)
        composeRule.waitForIdle()
        val recovered = spec
        assertThat(recovered).isNotEqualTo(beforeReturn.spec)

        // Another answer the old sources were still waiting for is no longer on the map.
        beforeReturn.missingTiles.note(asked)
        composeRule.waitForIdle()
        assertThat(spec).isEqualTo(recovered)
    }

    @Test
    fun aTileThatFailsWithAConnectionIsNotAskedForInALoop() {
        connect(false)
        sources.missingTiles.run { note(asked()) }
        connect(true)
        val recovered = spec

        sources.missingTiles.run { note(asked()) }
        composeRule.waitForIdle()
        assertThat(spec).isEqualTo(recovered)
    }

    @Test
    fun reliefMissingWithoutAConnectionReplacesTheSourcesOnlyWhileItIsDrawn() {
        val online = spec
        connect(false)
        val terrain = missingRelief.live
        terrain.note(terrain.asked())
        reliefStyle = null
        composeRule.waitForIdle()
        terrain.note(terrain.asked())

        connect(true)
        assertThat(spec).isEqualTo(online)

        reliefStyle = MapReliefStyle.LIGHT
        connect(false)
        missingRelief.live.run { note(asked()) }
        connect(true)
        assertThat(spec).isNotEqualTo(online)
    }

    @Test
    fun aDownloadedCountryOrANewArchiveReplacesTheSources() {
        val first = spec
        archives.archiveRevision.value = 2L
        composeRule.waitForIdle()
        val withCountry = spec
        assertThat(withCountry).isNotEqualTo(first)

        activeSource.value = sourceOf("planet-20261125")
        composeRule.waitForIdle()
        assertThat(spec).isNotEqualTo(withCountry)
    }

    private fun connect(online: Boolean) {
        isOnline = online
        composeRule.waitForIdle()
    }

    private fun sourceOf(archive: String) = VectorTileSource(
        basemapArchiveName = archive,
        basemapUrl = "https://tiles.example/$archive",
        maximumZoom = 15
    )

    /** A country downloaded without its extra detail, so held no deeper than zoom 14. */
    private class Archives : OfflineTileArchiveSource {
        override val archiveRevision = MutableStateFlow(1L)
        override val maximumBasemapZoom = MutableStateFlow(14)
        override val maximumExtrasZoom = MutableStateFlow(14)
        override fun readBasemapTile(address: TileAddress): ByteArray? = null
        override fun readExtrasTile(address: TileAddress): ByteArray? = null
        override fun containsTile(address: TileAddress): Boolean = false
    }
}
