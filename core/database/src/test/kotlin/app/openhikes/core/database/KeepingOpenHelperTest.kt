package app.openhikes.core.database

import android.content.Context
import android.database.sqlite.SQLiteDatabaseCorruptException
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.storage.LibraryStorageState
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A file SQLite reports corrupt after the launch opened it on disk is closed and stays closed: the
 * framework helper would open it again at the next use, and the launch would write on into it.
 */
@RunWith(RobolectricTestRunner::class)
class KeepingOpenHelperTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val file: File = context.getDatabasePath("keeping-open-helper.db")
    private val opening = LibraryOpening()
    private val keeping = KeepingCallback(TableCallback())
    private val helper = KeepingOpenHelper(
        onDisk = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(file.path)
                .callback(keeping)
                .allowDataLossOnRecovery(false)
                .build()
        ),
        callback = keeping,
        makeTemporary = { error("The file opens on disk") },
        opening = opening
    ).also(opening::register)

    @After
    fun close() {
        helper.close()
    }

    @Test
    fun aFileReportedCorruptAfterOpeningIsNotOpenedAgainAndIsKept() {
        assertThat(opening.open()).isEqualTo(LibraryStorageState.DURABLE)
        helper.writableDatabase.execSQL("INSERT INTO hikes (title) VALUES ('Thumsee Loop')")
        val kept = file.readBytes()

        // What SQLite's report of a damaged page in the middle of the launch calls.
        keeping.onCorruption(helper.writableDatabase)

        assertThat(runCatching { helper.writableDatabase }.exceptionOrNull())
            .isInstanceOf(SQLiteDatabaseCorruptException::class.java)
        assertThat(runCatching { helper.readableDatabase }.exceptionOrNull())
            .isInstanceOf(SQLiteDatabaseCorruptException::class.java)
        assertThat(file.readBytes()).isEqualTo(kept)
    }

    @Test
    fun aFileNeverReportedCorruptStaysOpen() {
        assertThat(opening.open()).isEqualTo(LibraryStorageState.DURABLE)

        helper.writableDatabase.execSQL("INSERT INTO hikes (title) VALUES ('Thumsee Loop')")

        helper.readableDatabase.query("SELECT COUNT(*) FROM hikes").use { cursor ->
            assertThat(cursor.moveToFirst()).isTrue()
            assertThat(cursor.getInt(0)).isEqualTo(1)
        }
    }

    private class TableCallback : SupportSQLiteOpenHelper.Callback(1) {
        override fun onCreate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE TABLE hikes (title TEXT NOT NULL)")
        }

        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }
}
