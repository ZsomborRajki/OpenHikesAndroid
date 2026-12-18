package app.openhikes.core.map

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.zip.Deflater
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MapLibreAmbientTileLookupTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun readsPlainAndCompressedTilesFromMapLibresCache() {
        val database = File(tempFolder.root, "maplibre-cache.db")
        val plain = "plain-png".encodeToByteArray()
        val packed = "packed-png".repeat(20).encodeToByteArray()
        SQLiteDatabase.openOrCreateDatabase(database, null).use { db ->
            db.execSQL(
                "CREATE TABLE tiles (url_template TEXT, pixel_ratio INTEGER, z INTEGER, x INTEGER, y INTEGER, " +
                    "data BLOB, compressed INTEGER)"
            )
            db.insert("tiles", null, row(TEMPLATE, z = 15, x = 1, y = 2, data = plain, compressed = false))
            db.insert("tiles", null, row(TEMPLATE, z = 15, x = 3, y = 4, data = deflate(packed), compressed = true))
        }
        val lookup = MapLibreAmbientTileLookup(database)

        assertThat(lookup.read(TEMPLATE, 15, 1, 2)).isEqualTo(plain)
        assertThat(lookup.read(TEMPLATE, 15, 3, 4)).isEqualTo(packed)
        assertThat(lookup.read(TEMPLATE, 15, 9, 9)).isNull()
        assertThat(lookup.read("https://elsewhere/{z}/{x}/{y}.png", 15, 1, 2)).isNull()
    }

    @Test
    fun aMissingOrForeignDatabaseReadsAsNothing() {
        assertThat(MapLibreAmbientTileLookup(File(tempFolder.root, "absent.db")).read(TEMPLATE, 1, 1, 1)).isNull()
        val notADatabase = tempFolder.newFile("garbage.db").apply { writeBytes(ByteArray(4_096) { 7 }) }
        assertThat(MapLibreAmbientTileLookup(notADatabase).read(TEMPLATE, 1, 1, 1)).isNull()
    }

    @Suppress("LongParameterList")
    private fun row(template: String, z: Int, x: Int, y: Int, data: ByteArray, compressed: Boolean) =
        ContentValues().apply {
            put("url_template", template)
            put("pixel_ratio", 1)
            put("z", z)
            put("x", x)
            put("y", y)
            put("data", data)
            put("compressed", if (compressed) 1 else 0)
        }

    private fun deflate(bytes: ByteArray): ByteArray {
        val deflater = Deflater()
        deflater.setInput(bytes)
        deflater.finish()
        val buffer = ByteArray(4_096)
        val size = deflater.deflate(buffer)
        deflater.end()
        return buffer.copyOf(size)
    }

    private companion object {
        const val TEMPLATE = "https://tile.thunderforest.com/outdoors/{z}/{x}/{y}.png?apikey=demo-key"
    }
}
