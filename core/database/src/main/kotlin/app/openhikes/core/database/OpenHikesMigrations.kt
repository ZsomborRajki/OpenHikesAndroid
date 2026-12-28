package app.openhikes.core.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * The migrations every build carries, and the versions the schemas were frozen at.
 *
 * Both schemas were frozen before the first build went to testers, at portable version
 * [PORTABLE_FROZEN_VERSION] and device-local version [LOCAL_FROZEN_VERSION]. The build exports
 * every version to `core/database/schemas/`, and those files are checked in: no released build
 * ever wrote an older file, so these are the oldest versions a hiker's phone can hold.
 *
 * A version bump ships with all of:
 * - the new version's exported schema, checked in beside the older ones, and its identity hash
 *   pinned in the database's migration test, which fails once a checked-in schema is rewritten;
 * - a [Migration] from the version before, added to [portable] or [local] (or an `@AutoMigration`
 *   on the database, which Room finds by itself);
 * - rows written at the older version in the migration tests, read back after migrating, which
 *   `MigrationTestHelper` builds from each exported schema from the frozen version up.
 *
 * A release build has no other way forward. Meeting a file it has no migration for, it leaves the
 * file exactly as it is and runs the launch on temporary storage (see [OpenHikesDatabases]); only a
 * debug build drops a database it cannot migrate.
 */
object OpenHikesMigrations {
    /** The oldest portable version a released build can find on disk: the first one exported. */
    const val PORTABLE_FROZEN_VERSION = 9

    /** The oldest device-local version a released build can find on disk: the first one exported. */
    const val LOCAL_FROZEN_VERSION = 4

    /** The portable version that began recording how many points a hike's raw trace holds. */
    internal const val PORTABLE_RAW_TRACE_COUNT_VERSION = 10

    /** The device-local version that began keeping the links hikes were shared by. */
    internal const val LOCAL_HIKE_LINKS_VERSION = 5

    internal const val PORTABLE_HIKE_REVISIONS_VERSION = 11
    internal const val LOCAL_DRIVE_CHECKPOINTS_VERSION = 6
    internal const val PORTABLE_PULL_RECEIPTS_VERSION = 12
    internal const val LOCAL_PENDING_CHECKPOINTS_VERSION = 7
    internal const val LOCAL_HEALTH_RECORDS_VERSION = 8

    internal const val PORTABLE_WATCH_RECEIPTS_VERSION = 13

    /** Portable library migrations, oldest first. */
    val portable: List<Migration> = listOf(
        PortableMigration9To10,
        PortableMigration10To11,
        PortableMigration11To12,
        PortableMigration12To13
    )

    /** Device-local migrations, oldest first. */
    val local: List<Migration> = listOf(LocalMigration4To5, LocalMigration5To6, LocalMigration6To7, LocalMigration7To8)
}

/** Old filings only knew whether a write was attempted. Preserve every possible deletion target. */
internal object LocalMigration7To8 : Migration(
    OpenHikesMigrations.LOCAL_PENDING_CHECKPOINTS_VERSION,
    OpenHikesMigrations.LOCAL_HEALTH_RECORDS_VERSION
) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE health_connect_export ADD COLUMN possible_records INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE health_connect_export ADD COLUMN confirmed_records INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE health_connect_export ADD COLUMN pending_records INTEGER")
        db.execSQL("UPDATE health_connect_export SET possible_records = 15 WHERE was_asked = 1")
    }
}

internal object PortableMigration12To13 : Migration(
    OpenHikesMigrations.PORTABLE_PULL_RECEIPTS_VERSION,
    OpenHikesMigrations.PORTABLE_WATCH_RECEIPTS_VERSION
) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE watch_walk_receipts (hike_id TEXT NOT NULL PRIMARY KEY)")
        // A v12 watch import can still be waiting for its inbox note. Preserve its evidence
        // before any deletion (including Drive) can run. Its pending intent has the full digest.
        // Old ids were 1–128 ASCII letters, digits or hyphens, a hyphen and 16 lowercase hex digits.
        db.execSQL(
            """
            INSERT INTO watch_walk_receipts (hike_id)
            SELECT id FROM hikes
            WHERE is_recording = 0 AND length(id) BETWEEN 18 AND 145
                AND substr(id, 1, length(id) - 17) NOT GLOB '*[^a-zA-Z0-9-]*'
                AND substr(id, -17, 1) = '-'
                AND substr(id, -16) NOT GLOB '*[^0-9a-f]*'
            """.trimIndent()
        )
    }
}

internal object PortableMigration11To12 : Migration(
    OpenHikesMigrations.PORTABLE_HIKE_REVISIONS_VERSION,
    OpenHikesMigrations.PORTABLE_PULL_RECEIPTS_VERSION
) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE hike_revisions ADD COLUMN applied_revision TEXT")
        HikeRevisions.install(db)
    }
}

internal object LocalMigration6To7 : Migration(
    OpenHikesMigrations.LOCAL_DRIVE_CHECKPOINTS_VERSION,
    OpenHikesMigrations.LOCAL_PENDING_CHECKPOINTS_VERSION
) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE pending_drive_checkpoints (account_id TEXT NOT NULL, hike_id TEXT NOT NULL, " +
                "revision TEXT NOT NULL, file_id TEXT NOT NULL, version_json TEXT NOT NULL, " +
                "PRIMARY KEY(account_id, hike_id))"
        )
    }
}

internal object PortableMigration10To11 : Migration(
    OpenHikesMigrations.PORTABLE_RAW_TRACE_COUNT_VERSION,
    OpenHikesMigrations.PORTABLE_HIKE_REVISIONS_VERSION
) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE hike_revisions (hike_id TEXT NOT NULL, revision TEXT NOT NULL, " +
                "deleted INTEGER NOT NULL, PRIMARY KEY(hike_id))"
        )
        HikeRevisions.install(db)
    }
}

internal object LocalMigration5To6 : Migration(
    OpenHikesMigrations.LOCAL_HIKE_LINKS_VERSION,
    OpenHikesMigrations.LOCAL_DRIVE_CHECKPOINTS_VERSION
) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE drive_checkpoints (account_id TEXT NOT NULL, hike_id TEXT NOT NULL, " +
                "revision TEXT NOT NULL, file_id TEXT NOT NULL, version_json TEXT NOT NULL, " +
                "PRIMARY KEY(account_id, hike_id))"
        )
    }
}

/**
 * Version 10 records how many points a hike's raw trace holds, so a backup refuses a trace whose
 * chunks went missing instead of writing the hike as one that never had a trace. Older rows stay
 * `NULL`: nothing on disk says whether their trace was ever there.
 */
internal object PortableMigration9To10 : Migration(
    OpenHikesMigrations.PORTABLE_FROZEN_VERSION,
    OpenHikesMigrations.PORTABLE_RAW_TRACE_COUNT_VERSION
) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE hikes ADD COLUMN raw_route_point_count INTEGER")
    }
}

/** Version 5 adds the links this device shared hikes by, of which an older version made none. */
internal object LocalMigration4To5 : Migration(
    OpenHikesMigrations.LOCAL_FROZEN_VERSION,
    OpenHikesMigrations.LOCAL_HIKE_LINKS_VERSION
) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `hike_links` (`link_key` TEXT NOT NULL, `hike_id` TEXT NOT NULL, " +
                "`digest` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `is_confirmed` INTEGER NOT NULL, " +
                "`is_stopping` INTEGER NOT NULL, PRIMARY KEY(`link_key`))"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_hike_links_hike_id` ON `hike_links` (`hike_id`)")
    }
}
