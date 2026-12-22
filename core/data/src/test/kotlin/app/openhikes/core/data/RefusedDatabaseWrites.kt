package app.openhikes.core.data

import androidx.room.RoomDatabase

private val OPERATIONS = listOf("INSERT", "UPDATE", "DELETE")

/**
 * Makes [database] refuse every write to [tables] (all of its tables unless named), or those of
 * [operations] alone, until [allowWrites], as SQLite refuses one when the disk is full: with an `SQLException`, thrown out of
 * the statement, whose transaction is rolled back.
 */
internal fun refuseWrites(
    database: RoomDatabase,
    tables: List<String> = tableNames(database),
    operations: List<String> = OPERATIONS
) {
    for (table in tables) {
        for (operation in operations) {
            database.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER ${triggerName(operation, table)} BEFORE $operation ON $table " +
                    "BEGIN SELECT RAISE(ABORT, 'database or disk is full'); END"
            )
        }
    }
}

internal fun allowWrites(database: RoomDatabase) {
    for (table in tableNames(database)) {
        for (operation in OPERATIONS) {
            database.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS ${triggerName(operation, table)}")
        }
    }
}

private fun triggerName(operation: String, table: String) = "refuse_${operation}_$table"

private fun tableNames(database: RoomDatabase): List<String> = database.openHelper.writableDatabase.query(
    "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' " +
        "AND name NOT IN ('android_metadata', 'room_master_table')"
).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
