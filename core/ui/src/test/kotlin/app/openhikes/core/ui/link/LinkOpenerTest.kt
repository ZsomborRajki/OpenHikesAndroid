package app.openhikes.core.ui.link

import android.app.Application
import android.content.Intent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.HealthConnectLinks
import app.openhikes.core.model.LegalLinks
import app.openhikes.core.model.OsmContactLinks
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A link of a kind the app uses opens where an app takes it, and does nothing where none does or
 * Android refuses. A link of any other kind is never handed on.
 */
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

    /** Android compares schemes as they are written, and its browsers declare theirs in lowercase. */
    @Test
    fun everyKindOfLinkTheAppUsesOpensHoweverItsSchemeIsWritten() {
        val openLink = openerWithComposesOwnHandler()
        val links = listOf(
            LINK,
            "http://hut.example/Zimmer?Bett=2#Preise",
            LegalLinks.GITHUB_REPOSITORY_URL,
            checkNotNull(OsmContactLinks.dialLink("+49 8652 4350")),
            HealthConnectLinks.PROVIDER_UPDATE_URL
        )

        for (link in links) {
            val scheme = checkNotNull(link.toUri().scheme)
            for (written in listOf(link, scheme.uppercase() + link.removePrefix(scheme))) {
                openLink(written)

                assertWithMessage("what “%s” asked for", written)
                    .that(shadowOf(application).nextStartedActivity?.dataString).isEqualTo(link)
            }
        }
    }

    /**
     * Links come out of other people's files too. Android ends an app that hands on a `file:` link,
     * which Robolectric does not, so this asks that none is handed on at all.
     */
    @Test
    fun aLinkOfAnyOtherKindIsNotHandedOn() {
        val openLink = openerWithComposesOwnHandler()
        val links = listOf(
            "file:///sdcard/Download/shore.jpg",
            "FILE:///sdcard/Download/shore.jpg",
            " file:///sdcard/Download/shore.jpg",
            "content://app.openhikes.fileprovider/shared/shore.jpg",
            "intent://hut.example#Intent;scheme=https;end",
            "javascript:alert(1)",
            "openhikes://record",
            "www.hut.example",
            "/sdcard/Download/shore.jpg",
            ":",
            ""
        )

        for (link in links) {
            openLink(link)

            assertWithMessage("what “%s” asked for", link)
                .that(shadowOf(application).nextStartedActivity?.dataString).isNull()
        }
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
