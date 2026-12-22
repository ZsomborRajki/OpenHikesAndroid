package app.openhikes.core.testing.android

import android.content.ContentProvider
import android.content.ContentValues
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.ConcurrentHashMap

/**
 * Another app's document provider, such as Files or a cloud drive, behind the real
 * `ContentResolver`: each document answers with the bytes its own `open` returns, on the thread
 * that asked and handed the caller's [CancellationSignal], so a test can hold a file back, fail it
 * or ignore a cancelled open. Its documents have no display name. Register it for an authority with
 * `Robolectric.setupContentProvider`.
 */
class FakeDocumentProvider : ContentProvider() {
    private val documents = ConcurrentHashMap<Uri, (CancellationSignal?) -> ByteArray>()

    fun serve(uri: Uri, open: (CancellationSignal?) -> ByteArray) {
        documents[uri] = open
    }

    override fun onCreate(): Boolean = true

    override fun openTypedAssetFile(
        uri: Uri,
        mimeTypeFilter: String,
        opts: Bundle?,
        signal: CancellationSignal?
    ): AssetFileDescriptor {
        val open = documents[uri] ?: throw FileNotFoundException(uri.toString())
        val file = File.createTempFile("document", null, checkNotNull(context).cacheDir)
        file.writeBytes(open(signal))
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return AssetFileDescriptor(descriptor, 0, AssetFileDescriptor.UNKNOWN_LENGTH)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        0
}
