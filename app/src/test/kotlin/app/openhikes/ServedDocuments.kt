package app.openhikes

import android.net.Uri
import android.os.CancellationSignal
import app.openhikes.core.testing.android.FakeDocumentProvider
import org.robolectric.Robolectric
import org.robolectric.shadows.ShadowContentResolver

/**
 * Serves the document at [uriString] from another app's provider, so an import reads it through the
 * real `ContentResolver`. [open] answers each time the document is opened, on the thread that asked,
 * and may keep it waiting the way a slow cloud drive does.
 */
internal fun serveDocument(uriString: String, open: (CancellationSignal?) -> ByteArray): Uri {
    val uri = Uri.parse(uriString)
    val provider = ShadowContentResolver.getProvider(uri) as? FakeDocumentProvider
        ?: Robolectric.setupContentProvider(FakeDocumentProvider::class.java, uri.authority)
    provider.serve(uri, open)
    return uri
}
