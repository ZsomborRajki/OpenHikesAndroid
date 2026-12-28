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
 * Builds the device-local database at every exported version from the frozen one, from its
 * checked-in schema, and migrates it to the version this build creates; see
 * [OpenHikesDatabaseMigrationTest] for what fails here.
 */
@RunWith(RobolectricTestRunner::class)
class OpenHikesLocalDatabaseMigrationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private val everyColumn = FrozenSchemaRows(OpenHikesLocalDatabase::class.java)

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        OpenHikesLocalDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory()
    )

    @Test
    fun everyExportedSchemaKeepsTheIdentityItWasCheckedInWith() {
        assertThat(EXPORTED_IDENTITIES.keys)
            .containsAtLeastElementsIn(OpenHikesMigrations.LOCAL_FROZEN_VERSION..currentVersion())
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
        assertThat(current).isAtLeast(OpenHikesMigrations.LOCAL_FROZEN_VERSION)
        for (version in OpenHikesMigrations.LOCAL_FROZEN_VERSION..current) {
            val name = "local-from-$version.db"
            helper.createDatabase(name, version).close()
            helper.runMigrationsAndValidate(name, current, true, *OpenHikesMigrations.local.toTypedArray()).close()
        }
    }

    @Test
    fun localStateWrittenAtTheFrozenVersionIsThereAfterMigrating() {
        val name = "local-frozen.db"
        helper.createDatabase(name, OpenHikesMigrations.LOCAL_FROZEN_VERSION).apply {
            execSQL(FrozenLibraryRows.INSERT_LOCAL_STATE)
            close()
        }

        val migrated = helper.runMigrationsAndValidate(
            name,
            currentVersion(),
            true,
            *OpenHikesMigrations.local.toTypedArray()
        )

        migrated.query(
            "SELECT climb_meters FROM hike_local_state WHERE hike_id = '${FrozenLibraryRows.HIKE_ID}'"
        ).use { cursor ->
            assertThat(cursor.moveToFirst()).isTrue()
            assertThat(cursor.getDouble(0)).isEqualTo(FrozenLibraryRows.CLIMB_METERS)
        }
        migrated.close()
    }

    /** Every column of every table, not only the ones a hike's rows above happen to fill. */
    @Test
    fun everyColumnWrittenAtTheFrozenVersionKeepsItsValueAfterMigrating() {
        val name = "local-every-column.db"
        helper.createDatabase(name, OpenHikesMigrations.LOCAL_FROZEN_VERSION).apply {
            everyColumn.writeEveryTable(this, OpenHikesMigrations.LOCAL_FROZEN_VERSION)
            close()
        }

        val migrated = helper.runMigrationsAndValidate(
            name,
            currentVersion(),
            true,
            *OpenHikesMigrations.local.toTypedArray()
        )

        everyColumn.assertCarried(migrated, OpenHikesMigrations.LOCAL_FROZEN_VERSION, currentVersion())
        migrated.close()
    }

    private fun exportedIdentity(version: Int): String = InstrumentationRegistry.getInstrumentation().context.assets
        .open("${OpenHikesLocalDatabase::class.java.name}/$version.json")
        .bufferedReader()
        .use { reader ->
            Json.parseToJsonElement(reader.readText()).jsonObject
                .getValue("database").jsonObject
                .getValue("identityHash").jsonPrimitive.content
        }

    private fun currentVersion(): Int = compiledSchema().first

    @Test
    fun versionFiveKeepsItsLinksAndStartsWithNoDriveCheckpoints() {
        val name = "local-before-sync.db"
        helper.createDatabase(name, OpenHikesMigrations.LOCAL_HIKE_LINKS_VERSION).apply {
            execSQL("INSERT INTO hike_links VALUES ('key', 'hike', 'digest', 2, 1, 0)")
            close()
        }
        val migrated = helper.runMigrationsAndValidate(
            name,
            currentVersion(),
            true,
            *OpenHikesMigrations.local.toTypedArray()
        )
        migrated.query("SELECT link_key FROM hike_links").use {
            assertThat(it.moveToFirst()).isTrue()
            assertThat(it.getString(0)).isEqualTo("key")
        }
        migrated.query("SELECT * FROM drive_checkpoints").use { assertThat(it.count).isEqualTo(0) }
        migrated.close()
    }

    @Test
    fun existingSyncHistorySurvivesWithoutAnInventedPull() {
        val name = "drive_checkpoints-history.db"
        helper.createDatabase(name, OpenHikesMigrations.LOCAL_DRIVE_CHECKPOINTS_VERSION).apply {
            execSQL("INSERT INTO drive_checkpoints VALUES ('account','hill','prior','file','{}')")
            close()
        }
        val migrated = helper.runMigrationsAndValidate(
            name,
            currentVersion(),
            true,
            *OpenHikesMigrations.local.toTypedArray()
        )
        migrated.query("SELECT revision, file_id FROM drive_checkpoints").use {
            assertThat(it.moveToFirst()).isTrue()
            assertThat(it.getString(0)).isEqualTo("prior")
            assertThat(it.getString(1)).isEqualTo("file")
        }
        migrated.query("SELECT * FROM pending_drive_checkpoints").use { assertThat(it.count).isEqualTo(0) }
        migrated.close()
    }

    @Test
    fun legacyFilingsKeepPossibleCleanupTargetsWithoutSchedulingSettledHikes() {
        val name = "health-filings.db"
        helper.createDatabase(name, OpenHikesMigrations.LOCAL_PENDING_CHECKPOINTS_VERSION).apply {
            execSQL("INSERT INTO health_connect_export VALUES ('asked', 1, 1, 1), ('new', 2, 1, 0), ('done', 3, 0, 1)")
            close()
        }
        val migrated = helper.runMigrationsAndValidate(
            name,
            currentVersion(),
            true,
            *OpenHikesMigrations.local.toTypedArray()
        )
        migrated.query(
            "SELECT possible_records, pending_records, is_owed, confirmed_records " +
                "FROM health_connect_export ORDER BY version"
        ).use {
            assertThat(it.moveToFirst()).isTrue()
            assertThat(it.getInt(0)).isEqualTo(15)
            assertThat(it.isNull(1)).isTrue()
            assertThat(it.getInt(2)).isEqualTo(1)
            assertThat(it.getInt(3)).isEqualTo(0)
            assertThat(it.moveToNext()).isTrue()
            assertThat(it.getInt(0)).isEqualTo(0)
            assertThat(it.isNull(1)).isTrue()
            assertThat(it.moveToNext()).isTrue()
            assertThat(it.getInt(0)).isEqualTo(15)
            assertThat(it.getInt(2)).isEqualTo(0)
        }
        migrated.close()
    }

    /** The version and identity hash Room writes into a database this build creates. */
    private fun compiledSchema(): Pair<Int, String> {
        val database = Room.inMemoryDatabaseBuilder(context, OpenHikesLocalDatabase::class.java).build()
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
         * The identity of every device-local schema in `schemas/`, as it was checked in. A version's
         * identity is added here when it is first exported and never changed afterwards.
         */
        val EXPORTED_IDENTITIES = mapOf(
            4 to "eb75a437ae0b0135c16e1e377623a933",
            5 to "f1e7a84707bbb429aa2cc2d79dbf6c59",
            6 to "c9e7e783ec9823671f54d66c73111e31",
            7 to "6c12a7b5838239d99b6f6b958a96e223",
            8 to "666e6106976ba1ab40138b7b3dc8282a"
        )
    }
}
