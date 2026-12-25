package app.openhikes.core.data

import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileCorridor
import app.openhikes.core.model.KeptTileKey
import app.openhikes.core.model.KeptTileSource
import app.openhikes.core.model.RouteCoordinate
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A launch that cannot read a hike's claim file, or the folder of them all, and the launch after it.
 *
 * Two tests put something in the way on disk (a folder where the file belongs, a file where the
 * folder belongs), which fails for every user on every file system, as taking the read permission
 * away does not. The others keep the real file in place and fail its reading through the store's
 * reader, so that the file itself shows what the launch did to it.
 */
class FileKeptTileStoreUnreadClaimsTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var root: File
    private val unread = HikeId("first-hike")
    private val other = HikeId("second-hike")
    private val third = HikeId("third-hike")
    private val onlyUnread = basemap(x = 1)
    private val shared = basemap(x = 2)
    private val onlyOther = basemap(x = 3)
    private val browsed = basemap(x = 4)

    @Before
    fun createRoot() {
        root = tempFolder.newFolder("kept")
    }

    @Test
    fun aClaimFileThatCannotBeReadCostsNoTile() = runTest {
        keepTheTilesOfTwoHikes()
        val setAside = File(root, "set-aside")
        assertThat(claimFile(unread).renameTo(setAside)).isTrue()
        assertThat(claimFile(unread).mkdir()).isTrue()

        val launch = store()
        launch.load()

        assertThat(launch.read(onlyUnread)).isEqualTo(TILE_BYTES)
        assertThat(launch.usage.value.tilesByHike).containsExactly(other, 2)

        assertThat(claimFile(unread).delete()).isTrue()
        assertThat(setAside.renameTo(claimFile(unread))).isTrue()
        assertEveryTileAndClaimIsThere(store())
    }

    @Test
    fun aClaimsFolderThatCannotBeReadCostsNoTile() = runTest {
        keepTheTilesOfTwoHikes()
        val claimsDir = File(root, "claims")
        val setAside = File(root, "set-aside")
        assertThat(claimsDir.renameTo(setAside)).isTrue()
        claimsDir.writeText("not a folder")

        val launch = store()
        launch.load()
        // No list could be read, so letting go of one hike's tiles says nothing about the others'.
        launch.releaseHike(third)

        listOf(onlyUnread, shared, onlyOther).forEach { assertThat(launch.read(it)).isEqualTo(TILE_BYTES) }
        assertThat(launch.usage.value.tilesByHike).isEmpty()
        assertThat(launch.usage.value.hasUnreadClaims).isTrue()

        assertThat(claimsDir.delete()).isTrue()
        assertThat(setAside.renameTo(claimsDir)).isTrue()
        assertEveryTileAndClaimIsThere(store())
    }

    @Test
    fun aClaimsFolderThatIsNotThereYetClaimsNothing() = runTest {
        // The first tile landed, and the app ended before its claim made the folder.
        val leftOver = leaveATileNobodyClaims()

        store().load()

        assertThat(leftOver.exists()).isFalse()
    }

    @Test
    fun whatIsReallyLeftOverIsSweptByTheNextLaunchThatReadsEveryClaim() = runTest {
        keepTheTilesOfTwoHikes()
        val leftOver = leaveATileNobodyClaims()

        store(unreadable = setOf(unread)).load()

        assertThat(leftOver.exists()).isTrue()

        val next = store()
        assertEveryTileAndClaimIsThere(next)
        assertThat(leftOver.exists()).isFalse()
    }

    @Test
    fun aTornAppendAfterLoadCannotSwallowTheNextSuccessfulClaim() = runTest {
        val launch = store()
        launch.keep(unread, onlyUnread, TILE_BYTES)
        // The disk filled before the claim's last field and newline reached it.
        claimFile(unread).appendText("openhikes-basemap 14 2 ")
        assertThat(launch.keep(unread, browsed, TILE_BYTES)).isEqualTo(KeepTileOutcome.KEPT)

        val next = store()
        next.load()

        assertThat(next.usage.value.tilesByHike).containsExactly(unread, 2)
        assertThat(next.read(browsed)).isEqualTo(TILE_BYTES)
        assertThat(next.read(onlyUnread)).isEqualTo(TILE_BYTES)
    }

    @Test
    fun tilesBrowsedInThatLaunchJoinTheClaimsItCouldNotRead() = runTest {
        keepTheTilesOfTwoHikes()
        // A crash's half line, which that launch cannot see to drop.
        claimFile(unread).appendText("openhikes-basem")

        val launch = store(unreadable = setOf(unread))
        assertThat(launch.keep(unread, browsed, TILE_BYTES)).isEqualTo(KeepTileOutcome.KEPT)
        assertThat(launch.keep(unread, onlyUnread, TILE_BYTES)).isEqualTo(KeepTileOutcome.KEPT)

        val next = store()
        next.load()
        assertThat(next.usage.value.tilesByHike).containsExactly(unread, 3, other, 2)
        assertThat(next.usage.value.totalBytes).isEqualTo(4L * TILE_BYTES.size)
        assertThat(next.read(browsed)).isEqualTo(TILE_BYTES)
    }

    @Test
    fun aClaimThatCannotBeAddedCostsNoTileTheUnreadClaimsMayName() = runTest {
        keepTheTilesOfTwoHikes()
        assertThat(claimFile(unread).delete()).isTrue()
        assertThat(claimFile(unread).mkdir()).isTrue()

        val launch = store()
        assertThat(launch.keep(unread, onlyUnread, TILE_BYTES)).isEqualTo(KeepTileOutcome.FAILED)

        assertThat(launch.read(onlyUnread)).isEqualTo(TILE_BYTES)
    }

    @Test
    fun anEditedLineLeavesClaimsThatCouldNotBeReadAsTheyAre() = runTest {
        keepTheTilesOfTwoHikes()
        val launch = store(unreadable = setOf(unread))
        launch.keep(unread, browsed, TILE_BYTES)
        val claimed = claimFile(unread).readText()
        val farFromEveryTile = KeptTileCorridor.around(listOf(RouteCoordinate(47.0, 11.0)))

        assertThat(launch.releaseOutside(unread, farFromEveryTile).isFailure).isTrue()

        assertThat(claimFile(unread).readText()).isEqualTo(claimed)
        assertThat(launch.keep(unread, basemap(x = 5), TILE_BYTES)).isEqualTo(KeepTileOutcome.REFUSED_RELEASED)
        val next = store()
        next.load()
        assertThat(next.usage.value.tilesByHike).containsExactly(unread, 3, other, 2)
    }

    @Test
    fun deletingTheHikeWhoseClaimsCouldNotBeReadDeletesItsTiles() = runTest {
        keepTheTilesOfTwoHikes()
        val launch = store(unreadable = setOf(unread))
        launch.keep(unread, browsed, TILE_BYTES)

        assertThat(launch.releaseHike(unread).isSuccess).isTrue()

        assertThat(claimFile(unread).exists()).isFalse()
        assertThat(launch.read(onlyUnread)).isNull()
        assertThat(launch.read(browsed)).isNull()
        assertThat(launch.read(shared)).isEqualTo(TILE_BYTES)
        assertThat(launch.read(onlyOther)).isEqualTo(TILE_BYTES)
        assertThat(launch.usage.value.tilesByHike).containsExactly(other, 2)
        assertThat(launch.usage.value.totalBytes).isEqualTo(2L * TILE_BYTES.size)
    }

    @Test
    fun deletingOneOfTwoSuchHikesKeepsWhatTheOtherMayClaim() = runTest {
        keepTheTilesOfTwoHikes()
        val launch = store(unreadable = setOf(unread, other))

        assertThat(launch.releaseHike(unread).isSuccess).isTrue()

        assertThat(launch.read(shared)).isEqualTo(TILE_BYTES)
        assertThat(launch.read(onlyOther)).isEqualTo(TILE_BYTES)
        val next = store()
        next.load()
        assertThat(next.usage.value.tilesByHike).containsExactly(other, 2)
        assertThat(next.read(onlyUnread)).isNull()
    }

    @Test
    fun deletingAnotherHikeKeepsTheTileItSharedWithTheUnreadClaims() = runTest {
        keepTheTilesOfTwoHikes()
        val launch = store(unreadable = setOf(unread))

        assertThat(launch.releaseHike(other).isSuccess).isTrue()

        assertThat(launch.usage.value.totalBytes).isEqualTo(0L)
        assertThat(launch.usage.value.hasUnreadClaims).isTrue()
        assertThat(launch.read(shared)).isEqualTo(TILE_BYTES)
        val next = store()
        next.load()
        assertThat(next.usage.value.tilesByHike).containsExactly(unread, 2)
        assertThat(next.read(shared)).isEqualTo(TILE_BYTES)
        assertThat(next.read(onlyOther)).isNull()
    }

    @Test
    fun deletingEveryTileDeletesThoseOfUnreadClaimsToo() = runTest {
        keepTheTilesOfTwoHikes()
        val launch = store(unreadable = setOf(unread))

        assertThat(launch.usage.value.hasUnreadClaims).isFalse()
        launch.load()
        assertThat(launch.usage.value.hasUnreadClaims).isTrue()
        assertThat(launch.clear().isSuccess).isTrue()
        assertThat(launch.usage.value.hasUnreadClaims).isFalse()

        assertThat(root.walk().filter { it.isFile }.toList()).isEmpty()
        // Every claim is known again, so a tile the last hike lets go of is deleted at once.
        launch.keep(other, browsed, TILE_BYTES)
        launch.releaseHike(other)
        assertThat(launch.read(browsed)).isNull()
    }

    /** [unread] keeps [onlyUnread] and [shared]; [other] keeps [shared] and [onlyOther]. */
    private suspend fun TestScope.keepTheTilesOfTwoHikes() {
        val store = store()
        store.keep(unread, onlyUnread, TILE_BYTES)
        store.keep(unread, shared, TILE_BYTES)
        store.keep(other, shared, bytes = null)
        store.keep(other, onlyOther, TILE_BYTES)
    }

    private suspend fun assertEveryTileAndClaimIsThere(store: FileKeptTileStore) {
        store.load()
        assertThat(store.usage.value.tilesByHike).containsExactly(unread, 2, other, 2)
        assertThat(store.usage.value.totalBytes).isEqualTo(3L * TILE_BYTES.size)
        listOf(onlyUnread, shared, onlyOther).forEach { assertThat(store.read(it)).isEqualTo(TILE_BYTES) }
    }

    private fun leaveATileNobodyClaims(): File = File(root, "tiles/openhikes-basemap/14/9/9.tile").apply {
        parentFile?.mkdirs()
        writeBytes(TILE_BYTES)
    }

    /** A launch that cannot read the claim files of [unreadable]. */
    private fun TestScope.store(unreadable: Set<HikeId> = emptySet()): FileKeptTileStore {
        val unreadableFiles = unreadable.map(::claimFile)
        return FileKeptTileStore(
            root = root,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            freeBytes = { Long.MAX_VALUE },
            readClaimLines = { file ->
                if (file in unreadableFiles) throw IOException("Reading refused by the test")
                file.readLines()
            }
        )
    }

    /** A claim file is named by its hike's id in hexadecimal. */
    private fun claimFile(hikeId: HikeId): File {
        val encoded = hikeId.value.toByteArray().joinToString(separator = "") { "%02x".format(Locale.ROOT, it) }
        return File(root, "claims/$encoded.claims")
    }

    private fun basemap(x: Int) = KeptTileKey(KeptTileSource.OPENHIKES_BASEMAP, z = 14, x = x, y = 1)

    private companion object {
        val TILE_BYTES = byteArrayOf(1, 2, 3, 4)
    }
}
