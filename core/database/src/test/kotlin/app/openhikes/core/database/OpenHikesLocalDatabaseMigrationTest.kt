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

    private fun exportedIdentity(version: Int): String = InstrumentationRegistry.getInstrumentation().context.assets
        .open("${OpenHikesLocalDatabase::class.java.name}/$version.json")
        .bufferedReader()
        .use { reader ->
            Json.parseToJsonElement(reader.readText()).jsonObject
                .getValue("database").jsonObject
                .getValue("identityHash").jsonPrimitive.content
        }

    private fun currentVersion(): Int {
        val database = Room.inMemoryDatabaseBuilder(context, OpenHikesLocalDatabase::class.java).build()
        return try {
            database.openHelper.writableDatabase.version
        } finally {
            database.close()
        }
    }

    private companion object {
        /**
         * The identity of every device-local schema in `schemas/`, as it was checked in. A version's
         * identity is added here when it is first exported and never changed afterwards.
         */
        val EXPORTED_IDENTITIES = mapOf(4 to "eb75a437ae0b0135c16e1e377623a933")
    }
}
