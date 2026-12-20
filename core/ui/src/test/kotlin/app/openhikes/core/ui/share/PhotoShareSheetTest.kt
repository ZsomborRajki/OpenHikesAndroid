package app.openhikes.core.ui.share

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PhotoShareSheetTest {
    @Test
    fun aLinkSharedInsteadOfAPictureSaysSoInTheSheetsPreview() {
        val chooser = PhotoShareSheet.textChooserIntent(
            text = SOURCE_PAGE,
            chooserTitle = "Share",
            previewTitle = "Link to this photo on Wikimedia Commons"
        )

        assertThat(chooser.action).isEqualTo(Intent.ACTION_CHOOSER)
        val send = checkNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertThat(send.action).isEqualTo(Intent.ACTION_SEND)
        assertThat(send.type).isEqualTo("text/plain")
        assertThat(send.getStringExtra(Intent.EXTRA_TEXT)).isEqualTo(SOURCE_PAGE)
        assertThat(send.getStringExtra(Intent.EXTRA_TITLE)).isEqualTo("Link to this photo on Wikimedia Commons")
        assertThat(send.hasExtra(Intent.EXTRA_SUBJECT)).isFalse()
        assertThat(send.hasExtra(Intent.EXTRA_STREAM)).isFalse()
    }

    @Test
    fun plainTextGoesWithoutAPreviewTitleOrSubject() {
        val chooser = PhotoShareSheet.textChooserIntent(text = SOURCE_PAGE, chooserTitle = "Share")

        val send = checkNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertThat(send.hasExtra(Intent.EXTRA_TITLE)).isFalse()
        assertThat(send.hasExtra(Intent.EXTRA_SUBJECT)).isFalse()
    }

    @Test
    fun placeTextIncludesSubjectAndChooserTitle() {
        val chooser = PhotoShareSheet.textChooserIntent(
            text = PLACE_BODY,
            chooserTitle = "Share place",
            subject = "Thumsee Spring"
        )

        assertThat(chooser.action).isEqualTo(Intent.ACTION_CHOOSER)
        assertThat(chooser.getCharSequenceExtra(Intent.EXTRA_TITLE)).isEqualTo("Share place")
        val send = checkNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertThat(send.action).isEqualTo(Intent.ACTION_SEND)
        assertThat(send.type).isEqualTo("text/plain")
        assertThat(send.getStringExtra(Intent.EXTRA_SUBJECT)).isEqualTo("Thumsee Spring")
        assertThat(send.getStringExtra(Intent.EXTRA_TEXT)).isEqualTo(PLACE_BODY)
        assertThat(send.hasExtra(Intent.EXTRA_STREAM)).isFalse()
    }

    @Test
    fun openTextReportsSuccessAndCatchesMissingOrDeniedChooser() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val launched = mutableListOf<Intent>()

        val opened = PhotoShareSheet.openText(
            context = context,
            text = PLACE_BODY,
            chooserTitle = "Share place",
            subject = "Thumsee Spring",
            startActivity = { launched += it }
        )
        assertThat(opened).isTrue()
        assertThat(launched).hasSize(1)

        val missing = PhotoShareSheet.openText(
            context = context,
            text = PLACE_BODY,
            chooserTitle = "Share place",
            subject = "Thumsee Spring",
            startActivity = { throw ActivityNotFoundException("no chooser") }
        )
        assertThat(missing).isFalse()

        val denied = PhotoShareSheet.openText(
            context = context,
            text = PLACE_BODY,
            chooserTitle = "Share place",
            subject = "Thumsee Spring",
            startActivity = { throw SecurityException("denied") }
        )
        assertThat(denied).isFalse()
    }

    @Test
    fun openReturnsFalseWithoutLaunchingWhenProviderRefusesFile() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        var launched = false

        val opened = PhotoShareSheet.open(
            context = context,
            file = File(context.filesDir, "outside-shared-photos.jpeg"),
            displayName = "Ridge Loop.jpeg",
            mimeType = "image/jpeg",
            chooserTitle = "Share hike",
            startActivity = { launched = true }
        )

        assertThat(opened).isFalse()
        assertThat(launched).isFalse()
    }

    private companion object {
        const val SOURCE_PAGE = "https://commons.wikimedia.org/wiki/File:Thumsee_in_autumn.jpg"
        const val PLACE_BODY = "Thumsee Spring\n47.72100, 12.83000\nhttps://www.openstreetmap.org/node/123456"
    }
}
