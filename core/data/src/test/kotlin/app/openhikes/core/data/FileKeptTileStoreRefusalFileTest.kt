package app.openhikes.core.data

import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileCorridor
import app.openhikes.core.model.KeptTileKey
import app.openhikes.core.model.KeptTileQuota
import app.openhikes.core.model.KeptTileSource
import app.openhikes.core.model.RouteCoordinate
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * What the store's refusal files hold across a relaunch: after every way a refusal goes away (the
 * hike keeps the tile, its line is edited away from it, its tiles or every tile are deleted) a fresh
 * store over the same folder reads back exactly what the hike still misses, and a record a crash cut
 * short reads as nothing rather than as a smaller tile. The allowance holds two tiles here.
 */
class FileKeptTileStoreRefusalFileTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val earlier = HikeId("earlier-hike")
    private val later = HikeId("later-hike")
    private val awayFromTheEditedLine = stadiaAt(47.3, 11.0)
    private val onTheEditedLine = stadiaAt(47.0, 11.0)
    private val editedLine = KeptTileCorridor.around(listOf(RouteCoordinate(47.0, 11.0), RouteCoordinate(47.01, 11.0)))

    @Test
    fun aTileKeptAndThenEditedAwayFromDoesNotComeBackAsMissing() = runTest {
        val root = tempFolder.newFolder("kept")
        val store = laterRefusedTwoTiles(root)
        store.releaseHike(earlier)
        assertThat(store.keep(later, awayFromTheEditedLine, TILE_BYTES)).isEqualTo(KeepTileOutcome.KEPT)

        assertThat(store.releaseOutside(later, editedLine).isSuccess).isTrue()

        assertThat(store.usage.value.refusedTileCount(later, KeptTileQuota.STADIA)).isEqualTo(1)
        assertThat(missingAfterRelaunch(root)).isEqualTo(1)
    }

    @Test
    fun keepingOneRefusedTileLeavesOnlyTheOtherMissingAfterARelaunch() = runTest {
        val root = tempFolder.newFolder("kept")
        val store = laterRefusedTwoTiles(root)
        store.releaseHike(earlier)

        assertThat(store.keep(later, awayFromTheEditedLine, TILE_BYTES)).isEqualTo(KeepTileOutcome.KEPT)

        val reopened = reopen(root)
        assertThat(reopened.usage.value.refusedTileCount(later, KeptTileQuota.STADIA)).isEqualTo(1)
        // The one still missing is the one not kept: keeping it now settles the last refusal.
        assertThat(reopened.keep(later, onTheEditedLine, TILE_BYTES)).isEqualTo(KeepTileOutcome.KEPT)
        assertThat(reopened.usage.value.refusedByHike).isEmpty()
        assertThat(refusalFiles(root)).isEmpty()
        assertThat(missingAfterRelaunch(root)).isEqualTo(0)
    }

    @Test
    fun anEditedLineForgetsWhatWasRefusedAwayFromItAcrossARelaunch() = runTest {
        val root = tempFolder.newFolder("kept")
        val store = laterRefusedTwoTiles(root)

        assertThat(store.releaseOutside(later, editedLine).isSuccess).isTrue()

        assertThat(store.usage.value.refusedTileCount(later, KeptTileQuota.STADIA)).isEqualTo(1)
        assertThat(missingAfterRelaunch(root)).isEqualTo(1)
    }

    @Test
    fun deletingTheHikesTilesForgetsItsRefusalsAcrossARelaunch() = runTest {
        val root = tempFolder.newFolder("kept")
        val store = laterRefusedTwoTiles(root)

        assertThat(store.releaseHike(later).isSuccess).isTrue()

        assertThat(refusalFiles(root)).isEmpty()
        assertThat(missingAfterRelaunch(root)).isEqualTo(0)
    }

    @Test
    fun deletingEveryTileForgetsEveryRefusalAcrossARelaunch() = runTest {
        val root = tempFolder.newFolder("kept")
        val store = laterRefusedTwoTiles(root)

        assertThat(store.clear().isSuccess).isTrue()

        assertThat(refusalFiles(root)).isEmpty()
        assertThat(missingAfterRelaunch(root)).isEqualTo(0)
    }

    @Test
    fun aRecordForATileTheHikeKeepsIsDroppedFromTheFileAtLoad() = runTest {
        val root = tempFolder.newFolder("kept")
        val store = laterRefusedTwoTiles(root)
        val beforeKeeping = refusalFiles(root).single().readBytes()
        store.releaseHike(earlier)
        store.keep(later, awayFromTheEditedLine, TILE_BYTES)
        // As if the record saying the hike kept it had never reached the disk.
        refusalFiles(root).single().writeBytes(beforeKeeping)

        val reopened = reopen(root)

        assertThat(reopened.usage.value.refusedTileCount(later, KeptTileQuota.STADIA)).isEqualTo(1)
        // Checked against the hike's claims and written back, so dropping the claim cannot revive it.
        assertThat(reopened.releaseOutside(later, editedLine).isSuccess).isTrue()
        assertThat(missingAfterRelaunch(root)).isEqualTo(1)
    }

    @Test
    fun aRecordCutShortAtAnyByteReadsAsNothingAndTheNextOneStillCounts() = runTest {
        val root = tempFolder.newFolder("kept")
        laterRefusedTwoTiles(root)
        val file = refusalFiles(root).single()
        val records = file.readText().lines().filter { it.isNotEmpty() }.map { "$it\n" }
        assertThat(records).hasSize(2)
        val (first, last) = records

        for (cut in 0 until last.length) {
            file.writeText(first + last.take(cut))
            // A record is whole once everything before its line break is there.
            val expected = if (cut == last.length - 1) 2 else 1

            val reopened = reopen(root)

            assertThat(reopened.usage.value.refusedTileCount(later, KeptTileQuota.STADIA)).isEqualTo(expected)
            assertThat(reopened.keep(later, stadia(x = 7), TILE_BYTES)).isEqualTo(KeepTileOutcome.REFUSED_BY_QUOTA)
            assertThat(missingAfterRelaunch(root)).isEqualTo(expected + 1)
        }
    }

    @Test
    fun aRecordWhoseChecksumDoesNotMatchIsDropped() = runTest {
        val root = tempFolder.newFolder("kept")
        laterRefusedTwoTiles(root)
        val file = refusalFiles(root).single()
        // The size of the second record shrunk from four bytes to one, as a damaged disk could.
        val records = file.readText().lines().filter { it.isNotEmpty() }
        val damaged = records.last().replace(" 4 ", " 1 ")
        assertThat(damaged).isNotEqualTo(records.last())
        file.writeText(records.first() + "\n" + damaged + "\n")
        File(root, "refused/not-a-hike.tmp").writeText(records.first() + "\n")

        assertThat(missingAfterRelaunch(root)).isEqualTo(1)
        assertThat(File(root, "refused/not-a-hike.tmp").exists()).isFalse()
    }

    /** The earlier hike fills the allowance; the later one is refused a tile on and one off the edited line. */
    private suspend fun TestScope.laterRefusedTwoTiles(root: File): FileKeptTileStore {
        val store = store(root)
        store.keep(earlier, stadiaAt(46.0, 10.0), TILE_BYTES)
        store.keep(earlier, stadiaAt(46.5, 10.0), TILE_BYTES)
        assertThat(store.keep(later, awayFromTheEditedLine, TILE_BYTES)).isEqualTo(KeepTileOutcome.REFUSED_BY_QUOTA)
        assertThat(store.keep(later, onTheEditedLine, TILE_BYTES)).isEqualTo(KeepTileOutcome.REFUSED_BY_QUOTA)
        assertThat(store.usage.value.refusedTileCount(later, KeptTileQuota.STADIA)).isEqualTo(2)
        return store
    }

    private suspend fun TestScope.reopen(root: File): FileKeptTileStore = store(root).apply { load() }

    private suspend fun TestScope.missingAfterRelaunch(root: File): Int =
        reopen(root).usage.value.refusedTileCount(later, KeptTileQuota.STADIA)

    private fun refusalFiles(root: File): List<File> = File(root, "refused").listFiles().orEmpty().toList()

    private fun TestScope.store(root: File) = FileKeptTileStore(
        root = root,
        ioDispatcher = StandardTestDispatcher(testScheduler),
        freeBytes = { Long.MAX_VALUE },
        quotaLimit = { QUOTA_BYTES }
    )

    private fun stadia(x: Int) = KeptTileKey(KeptTileSource.STADIA_OUTDOORS, z = 15, x = x, y = 1)

    private fun stadiaAt(latitude: Double, longitude: Double, z: Int = 14): KeptTileKey {
        val n = (1 shl z).toDouble()
        val x = floor((longitude + 180.0) / 360.0 * n).toInt()
        val radians = latitude * PI / 180.0
        val y = floor((1.0 - ln(tan(radians) + 1.0 / cos(radians)) / PI) / 2.0 * n).toInt()
        return KeptTileKey(KeptTileSource.STADIA_OUTDOORS, z, x, y)
    }

    private companion object {
        val TILE_BYTES = byteArrayOf(1, 2, 3, 4)
        val QUOTA_BYTES = 2L * TILE_BYTES.size
    }
}
