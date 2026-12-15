package app.openhikes.core.map

import android.database.sqlite.SQLiteDatabase
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MapLibreCacheEntriesTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun database(vararg statements: String): File {
        val file = File(tempFolder.root, "maplibre-cache.db")
        SQLiteDatabase.openOrCreateDatabase(file, null).use { database ->
            database.execSQL("CREATE TABLE resources (id INTEGER PRIMARY KEY, url TEXT, data BLOB)")
            database.execSQL("CREATE TABLE tiles (id INTEGER PRIMARY KEY, url_template TEXT, data BLOB)")
            statements.forEach(database::execSQL)
        }
        return file
    }

    @Test
    fun anEmptiedDatabaseHasNoEntries() {
        assertThat(mapLibreCacheHasEntries(database())).isFalse()
    }

    @Test
    fun aTileOrAResourceIsAnEntry() {
        assertThat(mapLibreCacheHasEntries(database("INSERT INTO tiles (url_template) VALUES ('t')"))).isTrue()
        tempFolder.root.listFiles()?.forEach(File::delete)
        assertThat(mapLibreCacheHasEntries(database("INSERT INTO resources (url) VALUES ('style')"))).isTrue()
    }

    @Test
    fun anUnreadableDatabaseStillOffersAClear() {
        val notADatabase = tempFolder.newFile("maplibre-cache.db").apply { writeText("not sqlite") }

        assertThat(mapLibreCacheHasEntries(notADatabase)).isTrue()
    }
}
