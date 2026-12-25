package app.openhikes.core.ui.link

import android.app.Application
import android.content.Intent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A link opens where an app takes it, and does nothing where none does or Android refuses. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LinkOpenerTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val asked = mutableListOf<String>()

    @Test
    fun aLinkGoesToTheAppThatTakesIt() {
        val openLink = openerWithComposesOwnHandler()

        openLink(LINK)

        val opened = shadowOf(application).nextStartedActivity
        assertThat(opened.action).isEqualTo(Intent.ACTION_VIEW)
        assertThat(opened.dataString).isEqualTo(LINK)
    }

    /** Through Compose's own handler, so a Compose that throws something else here fails this. */
    @Test
    fun aLinkNoAppTakesDoesNothing() {
        shadowOf(application).checkActivities(true)
        val openLink = openerWithComposesOwnHandler()

        openLink(LINK)

        assertThat(shadowOf(application).nextStartedActivity).isNull()
    }

    @Test
    fun aLinkAndroidRefusesToOpenDoesNothing() {
        val openLink = openerOver(SecurityException("Permission Denial: starting Intent"))

        openLink(LINK)

        assertThat(asked).containsExactly(LINK)
    }

    @Test
    fun aFaultOfTheAppsOwnIsNotHidden() {
        val openLink = openerOver(IllegalStateException("a fault"))

        assertThrows(IllegalStateException::class.java) { openLink(LINK) }
    }

    private fun openerWithComposesOwnHandler(): (String) -> Unit {
        lateinit var openLink: (String) -> Unit
        composeRule.setContent { openLink = rememberLinkOpener() }
        composeRule.waitForIdle()
        return openLink
    }

    private fun openerOver(failure: RuntimeException): (String) -> Unit {
        lateinit var openLink: (String) -> Unit
        val handler = object : UriHandler {
            override fun openUri(uri: String) {
                asked += uri
                throw failure
            }
        }
        composeRule.setContent {
            CompositionLocalProvider(LocalUriHandler provides handler) { openLink = rememberLinkOpener() }
        }
        composeRule.waitForIdle()
        return openLink
    }

    private companion object {
        const val LINK = "https://commons.wikimedia.org/wiki/File:Thumsee_shore.jpg"
    }
}
