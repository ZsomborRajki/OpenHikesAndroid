package app.openhikes.core.database

import androidx.room.migration.Migration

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

    /** Portable library migrations, oldest first. */
    val portable: List<Migration> = emptyList()

    /** Device-local migrations, oldest first. */
    val local: List<Migration> = emptyList()
}
