package app.openhikes.core.database

import androidx.room.Database
import androidx.room.RoomDatabase
import app.openhikes.core.database.dao.HikeDao
import app.openhikes.core.database.dao.HikePhotoDao
import app.openhikes.core.database.dao.HikeRevisionDao
import app.openhikes.core.database.dao.HikeWalkDao
import app.openhikes.core.database.dao.TrailPointDao
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.database.entity.HikeOriginalRouteChunkEntity
import app.openhikes.core.database.entity.HikePhotoEntity
import app.openhikes.core.database.entity.HikeRawRouteChunkEntity
import app.openhikes.core.database.entity.HikeRevisionEntity
import app.openhikes.core.database.entity.HikeRouteChunkEntity
import app.openhikes.core.database.entity.HikeWalkEntity
import app.openhikes.core.database.entity.PendingCommonsPhotoEntity
import app.openhikes.core.database.entity.TrailPointEntity
import app.openhikes.core.database.entity.WatchWalkReceiptEntity

/**
 * Portable hiking library database (hikes, routes, places, photos, and walk history).
 * Excluded from automatic cloud backup via `data_extraction_rules.xml`.
 *
 * The schema is exported and frozen: raising `version` takes a migration and its test, see
 * [OpenHikesMigrations].
 */
@Database(
    entities = [
        HikeEntity::class,
        HikeRouteChunkEntity::class,
        HikeOriginalRouteChunkEntity::class,
        HikeRawRouteChunkEntity::class,
        TrailPointEntity::class,
        HikeWalkEntity::class,
        HikePhotoEntity::class,
        PendingCommonsPhotoEntity::class,
        HikeRevisionEntity::class,
        WatchWalkReceiptEntity::class
    ],
    version = 13,
    exportSchema = true
)
abstract class OpenHikesDatabase : RoomDatabase() {
    abstract fun hikeDao(): HikeDao

    abstract fun trailPointDao(): TrailPointDao

    abstract fun hikeWalkDao(): HikeWalkDao

    abstract fun hikePhotoDao(): HikePhotoDao

    abstract fun hikeRevisionDao(): HikeRevisionDao
}
