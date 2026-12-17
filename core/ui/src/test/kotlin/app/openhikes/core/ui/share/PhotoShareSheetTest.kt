package app.openhikes.core.ui.share

import android.content.Intent
import com.google.common.truth.Truth.assertThat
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
        assertThat(send.hasExtra(Intent.EXTRA_STREAM)).isFalse()
    }

    @Test
    fun plainTextGoesWithoutAPreviewTitle() {
        val chooser = PhotoShareSheet.textChooserIntent(text = SOURCE_PAGE, chooserTitle = "Share")

        val send = checkNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertThat(send.hasExtra(Intent.EXTRA_TITLE)).isFalse()
    }

    private companion object {
        const val SOURCE_PAGE = "https://commons.wikimedia.org/wiki/File:Thumsee_in_autumn.jpg"
    }
}
