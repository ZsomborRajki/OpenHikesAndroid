package app.openhikes.core.map

import android.database.sqlite.SQLiteDatabase
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings reading whether MapLibre's cache database holds anything, without ever harming it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MapLibreCacheHasEntriesTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun aCacheWithATileHasEntriesAndAnEmptyOneHasNone() {
        val database = File(tempFolder.root, "maplibre-cache.db")
        SQLiteDatabase.openOrCreateDatabase(database, null).use { db ->
            db.execSQL("CREATE TABLE tiles (url_template TEXT, z INTEGER, x INTEGER, y INTEGER, data BLOB)")
            db.execSQL("CREATE TABLE resources (url TEXT, data BLOB)")
        }

        assertThat(mapLibreCacheHasEntries(database)).isFalse()

        SQLiteDatabase.openDatabase(database.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("INSERT INTO tiles VALUES ('https://tiles/{z}/{x}/{y}.png', 1, 1, 1, x'00')")
        }

        assertThat(mapLibreCacheHasEntries(database)).isTrue()
    }

    @Test
    fun aCacheSqliteReportsCorruptIsNeverDeleted() {
        val database = File(tempFolder.root, "maplibre-cache.db")
        val corrupt = "SQLite format 3".encodeToByteArray() + ByteArray(4_096) { 0x5A }
        database.writeBytes(corrupt)

        assertThat(mapLibreCacheHasEntries(database)).isTrue()

        assertThat(database.isFile).isTrue()
        assertThat(database.readBytes()).isEqualTo(corrupt)
    }
}
