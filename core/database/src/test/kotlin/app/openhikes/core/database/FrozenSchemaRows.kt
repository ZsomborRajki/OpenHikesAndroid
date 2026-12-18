package app.openhikes.core.database

import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * One row in every table of an exported schema, with a value of its own in every column, and the
 * check that a migration carried each value it kept a column for.
 *
 * [FrozenLibraryRows] writes a hike as a phone holds it; this reaches every column, so a migration
 * that rebuilds a table and forgets to copy one of them, or copies it into the wrong column, fails
 * whichever column it is. A column the newer schema no longer has is not checked: dropping it is a
 * schema change the migration test already validates. Key columns that point at a hike all hold
 * [HIKE_KEY], so each table's row belongs to the one hike in `hikes`.
 */
internal class FrozenSchemaRows(private val databaseClass: Class<*>) {
    /** Writes the row of every table of [version] into [database], parents before children. */
    fun writeEveryTable(database: SupportSQLiteDatabase, version: Int) {
        val tables = tables(version).sortedBy { it.references.isNotEmpty() }
        for (table in tables) {
            val columns = table.columns
            val placeholders = columns.joinToString { "?" }
            database.execSQL(
                "INSERT INTO `${table.name}` (${columns.joinToString { "`${it.name}`" }}) VALUES ($placeholders)",
                columns.map { column -> valueFor(table, column) }.toTypedArray()
            )
        }
    }

    /** Fails unless every column [newerVersion] still has holds the value [writeEveryTable] wrote. */
    fun assertCarried(database: SupportSQLiteDatabase, frozenVersion: Int, newerVersion: Int) {
        val newer = tables(newerVersion).associateBy { it.name }
        for (table in tables(frozenVersion)) {
            val kept = newer[table.name]?.columns?.map { it.name }?.toSet() ?: continue
            for (column in table.columns.filter { it.name in kept }) {
                database.query("SELECT `${column.name}` FROM `${table.name}`").use { cursor ->
                    assertWithMessage("${table.name} lost its row migrating to $newerVersion")
                        .that(cursor.count)
                        .isEqualTo(1)
                    cursor.moveToFirst()
                    assertWithMessage("${table.name}.${column.name} after migrating to $newerVersion")
                        .that(read(cursor, column))
                        .isEqualTo(normalized(valueFor(table, column)))
                }
            }
        }
    }

    private fun valueFor(table: Table, column: Column): Any {
        val isHikeKey = (table.name == HIKES_TABLE && column.name == HIKES_KEY) || column.name in table.references
        return when (column.affinity) {
            "TEXT" -> if (isHikeKey) HIKE_KEY else "${table.name}.${column.name}"
            "INTEGER" -> column.ordinal + 1L
            "REAL" -> column.ordinal + 0.5
            "BLOB" -> "${table.name}.${column.name}".toByteArray()
            else -> error("${table.name}.${column.name} has an affinity this test does not write: ${column.affinity}")
        }
    }

    private fun normalized(value: Any): Any = if (value is ByteArray) value.toList() else value

    private fun read(cursor: Cursor, column: Column): Any? = when {
        cursor.isNull(0) -> null
        column.affinity == "TEXT" -> cursor.getString(0)
        column.affinity == "INTEGER" -> cursor.getLong(0)
        column.affinity == "REAL" -> cursor.getDouble(0)
        else -> cursor.getBlob(0).toList()
    }

    private fun tables(version: Int): List<Table> {
        val schema = InstrumentationRegistry.getInstrumentation().context.assets
            .open("${databaseClass.name}/$version.json")
            .bufferedReader()
            .use { Json.parseToJsonElement(it.readText()).jsonObject }
        return schema.getValue("database").jsonObject.getValue("entities").jsonArray.map { entity ->
            val table = entity.jsonObject
            Table(
                name = table.string("tableName"),
                columns = table.getValue("fields").jsonArray.mapIndexed { index, field ->
                    Column(field.jsonObject.string("columnName"), field.jsonObject.string("affinity"), index)
                },
                references = table["foreignKeys"]?.jsonArray.orEmpty()
                    .filter { it.jsonObject.string("table") == HIKES_TABLE }
                    .flatMap { key -> key.jsonObject.getValue("columns").jsonArray.map { it.jsonPrimitive.content } }
                    .toSet()
            )
        }
    }

    private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content

    private data class Table(val name: String, val columns: List<Column>, val references: Set<String>)

    private data class Column(val name: String, val affinity: String, val ordinal: Int)

    private companion object {
        const val HIKES_TABLE = "hikes"
        const val HIKES_KEY = "id"
        const val HIKE_KEY = "every-column-hike"
    }
}
