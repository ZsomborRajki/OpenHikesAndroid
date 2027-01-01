package app.openhikes

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.testing.android.FileProviderRootsRule
import app.openhikes.core.ui.share.HikeFileShareSheet
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HikeFileShareSheetProviderTest {
    @get:Rule
    val fileProviderRoots = FileProviderRootsRule()

    @Test
    fun aServedFileOpensTheSheet() {
        val launched = mutableListOf<Intent>()

        assertThat(openWith { launched += it }).isTrue()
        assertThat(launched.single().action).isEqualTo(Intent.ACTION_CHOOSER)
    }

    @Test
    fun aMissingOrRefusedSheetIsAnAnswerAndNotACrash() {
        assertThat(openWith { throw ActivityNotFoundException("no chooser") }).isFalse()
        assertThat(openWith { throw SecurityException("denied") }).isFalse()
    }

    private fun openWith(launch: (Intent) -> Unit): Boolean {
        val context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun startActivity(intent: Intent) = launch(intent)
        }
        val file = File(File(context.cacheDir, "shared_hikes").apply { mkdirs() }, "Ridge Loop.gpx")
            .apply { writeText("<gpx/>") }
        return HikeFileShareSheet.open(context, file, file.name, "application/gpx+xml", "Share hike")
    }
}
