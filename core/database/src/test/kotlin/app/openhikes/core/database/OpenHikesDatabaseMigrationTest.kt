package app.openhikes.core.database

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Builds the portable library at every exported version from the frozen one, from its checked-in
 * schema, and migrates it to the version this build creates. A version bump without its schema or
 * its migration, a migration that leaves a different schema than Room expects, and an entity
 * changed without a version bump all fail here, in the run that makes the change: the last is read
 * from the identity the compiled database writes, which no longer matches the one pinned for its
 * version, whichever order the build merged the schema files and ran KSP in.
 */
@RunWith(RobolectricTestRunner::class)
class OpenHikesDatabaseMigrationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private val everyColumn = FrozenSchemaRows(OpenHikesDatabase::class.java)

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        OpenHikesDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory()
    )

    @Test
    fun everyExportedSchemaKeepsTheIdentityItWasCheckedInWith() {
        assertThat(EXPORTED_IDENTITIES.keys)
            .containsAtLeastElementsIn(OpenHikesMigrations.PORTABLE_FROZEN_VERSION..currentVersion())
        for ((version, identity) in EXPORTED_IDENTITIES) {
            assertWithMessage(
                "Schema $version is no longer the one checked in. A changed entity takes a new version " +
                    "and a migration; an exported schema is never rewritten."
            ).that(exportedIdentity(version)).isEqualTo(identity)
        }
    }

    /**
     * Read from the database the compiled code creates, not from the schema files: the unit tests'
     * assets can be merged before KSP rewrites them, so only this check sees an entity changed
     * without a new version in the same run that changed it.
     */
    @Test
    fun theCurrentVersionHasTheIdentityThisBuildCompiled() {
        val (version, identity) = compiledSchema()
        assertWithMessage(
            "The entities of version $version changed without a new version. A changed entity takes a new " +
                "version, its exported schema, and a migration."
        ).that(identity).isEqualTo(EXPORTED_IDENTITIES[version])
        assertWithMessage("The checked-in schema $version is not the one this build compiled.")
            .that(exportedIdentity(version))
            .isEqualTo(identity)
    }

    @Test
    fun everyExportedVersionFromTheFrozenOneMigratesToTheCurrentSchema() {
        val current = currentVersion()
        assertThat(current).isAtLeast(OpenHikesMigrations.PORTABLE_FROZEN_VERSION)
        for (version in OpenHikesMigrations.PORTABLE_FROZEN_VERSION..current) {
            val name = "portable-from-$version.db"
            helper.createDatabase(name, version).close()
            helper.runMigrationsAndValidate(name, current, true, *OpenHikesMigrations.portable.toTypedArray()).close()
        }
    }

    @Test
    fun hikesWrittenAtTheFrozenVersionAreThereAfterMigrating() {
        val name = "portable-frozen.db"
        helper.createDatabase(name, OpenHikesMigrations.PORTABLE_FROZEN_VERSION).apply {
            execSQL(FrozenLibraryRows.INSERT_HIKE)
            execSQL(FrozenLibraryRows.INSERT_WALK)
            close()
        }

        val migrated = helper.runMigrationsAndValidate(
            name,
            currentVersion(),
            true,
            *OpenHikesMigrations.portable.toTypedArray()
        )

        val hikeQuery = "SELECT title, distance_meters, raw_route_point_count FROM hikes " +
            "WHERE id = '${FrozenLibraryRows.HIKE_ID}'"
        migrated.query(hikeQuery).use { cursor ->
            assertThat(cursor.moveToFirst()).isTrue()
            assertThat(cursor.getString(0)).isEqualTo(FrozenLibraryRows.HIKE_TITLE)
            assertThat(cursor.getDouble(1)).isEqualTo(FrozenLibraryRows.HIKE_DISTANCE_METERS)
            assertWithMessage("A row from before version 10 cannot say whether it kept a raw trace")
                .that(cursor.isNull(2))
                .isTrue()
        }
        migrated.query("SELECT COUNT(*) FROM hike_walks WHERE hike_id = '${FrozenLibraryRows.HIKE_ID}'").use { cursor ->
            assertThat(cursor.moveToFirst()).isTrue()
            assertThat(cursor.getInt(0)).isEqualTo(1)
        }
        migrated.close()
    }

    /** Every column of every table, not only the ones a hike's rows above happen to fill. */
    @Test
    fun everyColumnWrittenAtTheFrozenVersionKeepsItsValueAfterMigrating() {
        val name = "portable-every-column.db"
        helper.createDatabase(name, OpenHikesMigrations.PORTABLE_FROZEN_VERSION).apply {
            everyColumn.writeEveryTable(this, OpenHikesMigrations.PORTABLE_FROZEN_VERSION)
            close()
        }

        val migrated = helper.runMigrationsAndValidate(
            name,
            currentVersion(),
            true,
            *OpenHikesMigrations.portable.toTypedArray()
        )

        everyColumn.assertCarried(migrated, OpenHikesMigrations.PORTABLE_FROZEN_VERSION, currentVersion())
        migrated.close()
    }

    /** The check above fails for a migration that rebuilds a table and loses one column's values. */
    @Test
    fun aMigrationThatLosesAColumnsValuesFailsTheEveryColumnCheck() {
        val name = "portable-lost-column.db"
        val frozen = OpenHikesMigrations.PORTABLE_FROZEN_VERSION
        val database = helper.createDatabase(name, frozen)
        everyColumn.writeEveryTable(database, frozen)
        database.execSQL("UPDATE hike_walks SET end_reason_id = 'recorded'")

        val failure = runCatching { everyColumn.assertCarried(database, frozen, frozen) }.exceptionOrNull()

        database.close()
        assertThat(failure).isInstanceOf(AssertionError::class.java)
        assertThat(failure).hasMessageThat().contains("hike_walks.end_reason_id")
    }

    private fun exportedIdentity(version: Int): String = InstrumentationRegistry.getInstrumentation().context.assets
        .open("${OpenHikesDatabase::class.java.name}/$version.json")
        .bufferedReader()
        .use { reader ->
            Json.parseToJsonElement(reader.readText()).jsonObject
                .getValue("database").jsonObject
                .getValue("identityHash").jsonPrimitive.content
        }

    private fun currentVersion(): Int = compiledSchema().first

    @Test
    fun versionTenHikesSurviveAndTrackOnlyAfterJoiningSync() {
        val name = "portable-before-sync.db"
        helper.createDatabase(name, OpenHikesMigrations.PORTABLE_RAW_TRACE_COUNT_VERSION).apply {
            execSQL(FrozenLibraryRows.INSERT_HIKE)
            execSQL("UPDATE hikes SET raw_route_point_count = 0")
            close()
        }
        val migrated = helper.runMigrationsAndValidate(
            name,
            currentVersion(),
            true,
            *OpenHikesMigrations.portable.toTypedArray()
        )
        migrated.query("SELECT raw_route_point_count FROM hikes").use {
            assertThat(it.moveToFirst()).isTrue()
            assertThat(it.getInt(0)).isEqualTo(0)
        }
        migrated.query("SELECT * FROM hike_revisions").use { assertThat(it.count).isEqualTo(0) }
        migrated.execSQL("INSERT INTO hike_revisions VALUES ('${FrozenLibraryRows.HIKE_ID}', 'before', 0, NULL)")
        migrated.execSQL(FrozenLibraryRows.INSERT_WALK)
        migrated.query("SELECT revision FROM hike_revisions").use {
            assertThat(it.moveToFirst()).isTrue()
            assertThat(it.getString(0)).isNotEqualTo("before")
        }
        migrated.execSQL("DELETE FROM hikes")
        migrated.query("SELECT deleted FROM hike_revisions").use {
            assertThat(it.moveToFirst()).isTrue()
            assertThat(it.getInt(0)).isEqualTo(1)
        }
        migrated.close()
    }

    @Test
    fun existingSyncHistorySurvivesWithoutAnInventedPull() {
        val name = "hike_revisions-history.db"
        helper.createDatabase(name, OpenHikesMigrations.PORTABLE_HIKE_REVISIONS_VERSION).apply {
            execSQL("INSERT INTO hike_revisions VALUES ('hill','prior',0)")
            close()
        }
        val migrated = helper.runMigrationsAndValidate(
            name,
            currentVersion(),
            true,
            *OpenHikesMigrations.portable.toTypedArray()
        )
        migrated.query("SELECT revision, applied_revision FROM hike_revisions").use {
            assertThat(it.moveToFirst()).isTrue()
            assertThat(it.getString(0)).isEqualTo("prior")
            assertThat(it.isNull(1)).isTrue()
        }
        migrated.close()
    }

    @Test
    fun versionTwelveHikesSurviveWithoutInventedWatchReceipts() {
        val name = "portable-before-watch-receipts.db"
        helper.createDatabase(name, OpenHikesMigrations.PORTABLE_PULL_RECEIPTS_VERSION).apply {
            execSQL(FrozenLibraryRows.INSERT_HIKE)
            execSQL(FrozenLibraryRows.INSERT_WALK)
            close()
        }
        val migrated = helper.runMigrationsAndValidate(
            name,
            currentVersion(),
            true,
            *OpenHikesMigrations.portable.toTypedArray()
        )
        migrated.query("SELECT * FROM watch_walk_receipts").use { assertThat(it.count).isEqualTo(0) }
        migrated.query("SELECT * FROM hikes WHERE id = '${FrozenLibraryRows.HIKE_ID}'").use {
            assertThat(it.count).isEqualTo(1)
        }
        migrated.query("SELECT * FROM hike_walks WHERE hike_id = '${FrozenLibraryRows.HIKE_ID}'").use {
            assertThat(it.count).isEqualTo(1)
        }
        migrated.close()
    }

    @Test
    fun legacyWatchReceiptsSurviveDeletionEvenBeforeTheReceiverStarts() {
        val name = "portable-legacy-watch.db"
        val legacy = "watch-1--derived-0123456789abcdef"
        helper.createDatabase(name, OpenHikesMigrations.PORTABLE_PULL_RECEIPTS_VERSION).apply {
            val others = listOf("watch-1-0123456789abcdef0", "walk-0123456789abcdeg", "other.id-0123456789abcdef")
            for (id in others + legacy) {
                execSQL(FrozenLibraryRows.INSERT_HIKE.replace(FrozenLibraryRows.HIKE_ID, id))
            }
            close()
        }
        val migrated = helper.runMigrationsAndValidate(
            name,
            currentVersion(),
            true,
            *OpenHikesMigrations.portable.toTypedArray()
        )
        migrated.execSQL("DELETE FROM hikes")
        migrated.query("SELECT hike_id FROM watch_walk_receipts").use {
            assertThat(it.count).isEqualTo(1)
            assertThat(it.moveToFirst()).isTrue()
            assertThat(it.getString(0)).isEqualTo(legacy)
        }
        migrated.close()
    }

    /** The version and identity hash Room writes into a database this build creates. */
    private fun compiledSchema(): Pair<Int, String> {
        val database = Room.inMemoryDatabaseBuilder(context, OpenHikesDatabase::class.java).build()
        return try {
            val opened = database.openHelper.writableDatabase
            opened.query("SELECT identity_hash FROM room_master_table").use { cursor ->
                check(cursor.moveToFirst()) { "Room wrote no identity" }
                opened.version to cursor.getString(0)
            }
        } finally {
            database.close()
        }
    }

    private companion object {
        /**
         * The identity of every portable schema in `schemas/`, as it was checked in. A version's
         * identity is added here when it is first exported and never changed afterwards.
         */
        val EXPORTED_IDENTITIES = mapOf(
            9 to "8a6486396fcb65eda88fdc464c04a27f",
            10 to "edea433949b1efe8e0f802375ca454d3",
            11 to "17de721a4a2c04a85b18554cf441634e",
            12 to "a1d348ee217e443156f56bcc602ec3be",
            13 to "f1d69f3c418bb2b0bc623a8b997a8432"
        )
    }
}
