package app.openhikes.core.ui.format

import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LabelCaseTest {
    @Test
    fun capitalsFollowEachLanguagesOwnRules() {
        assertThat("Distance".uppercaseForLabel(Locale.US)).isEqualTo("DISTANCE")
        // Turkish keeps the dot on a capital i.
        assertThat("Yükseklik".uppercaseForLabel(Locale.forLanguageTag("tr"))).isEqualTo("YÜKSEKLİK")
        // Greek capitals drop their accents.
        assertThat("Απόσταση".uppercaseForLabel(Locale.forLanguageTag("el"))).isEqualTo("ΑΠΟΣΤΑΣΗ")
        assertThat("Διάρκεια".uppercaseForLabel(Locale.forLanguageTag("el"))).isEqualTo("ΔΙΑΡΚΕΙΑ")
    }
}
