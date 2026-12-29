package app.openhikes.core.data

import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.backup.ArchivedPlace
import app.openhikes.core.common.backup.ArchivedRoutePoint
import app.openhikes.core.common.backup.ArchivedWalk
import app.openhikes.core.common.sync.DriveGrant
import app.openhikes.core.common.sync.DriveHike
import app.openhikes.core.common.sync.DriveHikeCodec
import app.openhikes.core.database.OpenHikesDatabases
import app.openhikes.core.database.entity.HikePhotoEntity
import app.openhikes.core.database.entity.HikeWalkEntity
import app.openhikes.core.model.DriveConnection
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.testing.EnglishHikeTitleWords
import app.openhikes.core.testing.FakeDriveFiles
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.After

internal open class RoomDriveFixture {
    protected val codec = DriveHikeCodec(EnglishHikeTitleWords)
    protected val files = FakeDriveFiles()
    private val access = DriveGrant.Access("token")
    private val phones = mutableListOf<Phone>()
    protected val trail = ArchivedHike(
        id = "hill",
        title = "High point",
        distanceMeters = 400.0,
        dateEpochMillis = 39L,
        route = listOf(
            ArchivedRoutePoint(43.2, 17.3, 10.0, 1000L),
            ArchivedRoutePoint(43.3, 17.4, 20.0, 2000L),
            ArchivedRoutePoint(43.4, 17.5, 22.0, 7000L, boundary = RouteBoundary.PAUSED)
        ),
        places = listOf(ArchivedPlace("spring", 43.2, 17.3, name = "Spring")),
        walks = listOf(ArchivedWalk("outing", 11L, 14L, 42.0, 3.0))
    )

    @After
    fun close() {
        for (phone in phones) {
            phone.db.portable.close()
            phone.db.local.close()
        }
    }

    protected fun TestScope.phone(reader: DriveHikeCodec = codec) =
        Phone(StandardTestDispatcher(testScheduler), reader).also { phones.add(it) }

    protected suspend fun TestScope.paired(): Pair<Phone, Phone> {
        val first = phone()
        val second = phone()
        first.seed()
        first.sync()
        second.sync()
        return first to second
    }

    protected fun remote(): DriveHike = codec.decode("hill", files.records.values.single())

    protected fun photo() = HikePhotoEntity("picture", "hill", 83L, assetLocalIdentifier = "local-asset")

    protected fun walk(id: String) = HikeWalkEntity(id, "hill", 77L, 123L, 300.0, 10.0)

    protected inner class Phone(
        dispatcher: CoroutineDispatcher,
        reader: DriveHikeCodec,
        val db: OpenHikesDatabases = OpenHikesDatabases.inMemory(ApplicationProvider.getApplicationContext())
    ) : DriveLibraryEffects {
        val hikes = db.portable.hikeDao()
        val photos = db.portable.hikePhotoDao()
        val walks = db.portable.hikeWalkDao()
        val places = db.portable.trailPointDao()
        val local = db.local.hikeLocalStateDao()
        val changes = DriveLibraryChanges()
        val deleted = mutableListOf<HikeId>()
        var active = false
        private val connection = DriveConnection(files.account, "phone-${phones.size}")
        val forgotten = mutableListOf<HikeId>()
        val reroutes = mutableListOf<List<RouteCoordinate>>()
        val follow = mutableListOf<Boolean>()
        private val controller = DriveWalks(
            isActive = { active },
            onDeleted = { forgotten += it },
            onRerouted = { _, route -> reroutes.add(route) },
            commitFollow = { _, enabled, commit -> commit().also { if (it) follow.add(enabled) } }
        )
        val routeCommits = TrailRouteCommits()
        var afterPortableChange: suspend () -> Unit = {}
        private val library = DriveLibrary(db, reader, this, controller, changes, dispatcher, dispatcher, routeCommits)
        private val reconciler = RoomDriveReconciler(db, library, files, reader, dispatcher, dispatcher)

        suspend fun seed(archive: ArchivedHike = trail) {
            val rows = archive.toRestoredRows(emptyMap())
            hikes.insertHikeWithRoute(rows.hike, rows.routeChunks)
            places.insertAll(rows.places)
            rows.walks.forEach { walks.insert(it) }
            local.upsert(rows.localState)
        }

        suspend fun read() = library.read("hill").hike

        suspend fun sync(asConnection: DriveConnection = connection) = reconciler.sync(asConnection, access)

        fun loseCheckpoints() {
            db.local.openHelper.writableDatabase.execSQL("DELETE FROM drive_checkpoints")
        }

        suspend fun failCheckpoint(expected: ArchivedHike? = trail.copy(rawRoutePointCount = 0)) {
            val device = db.local.openHelper.writableDatabase
            device.execSQL(
                "CREATE TRIGGER stop_checkpoint BEFORE INSERT ON drive_checkpoints " +
                    "BEGIN SELECT RAISE(ABORT, 'checkpoint failed'); END"
            )
            assertThat(runCatching { sync() }.isFailure).isTrue()
            assertThat(read()).isEqualTo(expected)
            device.execSQL("DROP TRIGGER stop_checkpoint")
        }

        suspend fun expectRetry() {
            assertThat(runCatching { sync() }.exceptionOrNull()).isInstanceOf(IOException::class.java)
        }

        override suspend fun applyChange(id: HikeId, change: suspend () -> Boolean) =
            change().also { if (it) afterPortableChange() }

        val stoppedLinks = mutableListOf<HikeId>()

        override fun stopLinks(id: HikeId) {
            stoppedLinks.add(id)
        }

        override suspend fun deleted(id: HikeId) {
            deleted.add(id)
        }

        override suspend fun rerouted(id: HikeId, route: List<RouteCoordinate>) = Unit
    }
}
