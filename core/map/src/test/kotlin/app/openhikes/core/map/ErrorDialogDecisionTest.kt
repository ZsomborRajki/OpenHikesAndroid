package app.openhikes.core.map

import app.openhikes.releasetest.ErrorDialogDecision
import app.openhikes.releasetest.ErrorDialogVerdict
import app.openhikes.releasetest.WindowNode
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The release journey's decision about an error dialog of Android's over the screen: another
 * process's is dismissed, and the app's own fails the journey. The nodes are those of the API 36
 * dialog a CI emulator's System UI raised, as UiAutomator dumped them.
 */
class ErrorDialogDecisionTest {
    @Test
    fun anotherProcessThatIsNotRespondingIsWaitedFor() {
        val verdict = decide(notResponding("System UI isn't responding"))

        assertThat(verdict).isEqualTo(dismissWith(ErrorDialogDecision.WAIT_ID, "System UI isn't responding"))
    }

    @Test
    fun anotherProcessThatKeepsStoppingIsClosed() {
        val verdict = decide(keepsStopping("Bluetooth keeps stopping"))

        assertThat(verdict).isEqualTo(dismissWith(ErrorDialogDecision.CLOSE_ID, "Bluetooth keeps stopping"))
    }

    @Test
    fun theAppNotRespondingFailsTheJourneySayingSo() {
        val verdict = decide(notResponding("OpenHikes isn't responding"))

        val message = (verdict as ErrorDialogVerdict.Fail).message
        assertThat(message).contains("$APP_PACKAGE isn't responding")
        assertThat(message).contains("\"OpenHikes isn't responding\"")
    }

    @Test
    fun theAppKeepingStoppingFailsTheJourneySayingSo() {
        val verdict = decide(keepsStopping("OpenHikes keeps stopping"))

        val message = (verdict as ErrorDialogVerdict.Fail).message
        assertThat(message).contains("$APP_PACKAGE keeps stopping")
        assertThat(message).contains("\"OpenHikes keeps stopping\"")
    }

    @Test
    fun anAppProcessNamedByItsPackageIsTheAppsOwn() {
        val verdict = decide(notResponding("Process $APP_PACKAGE:widget isn't responding"))

        assertThat(verdict).isInstanceOf(ErrorDialogVerdict.Fail::class.java)
    }

    @Test
    fun theDialogIsToldByItsIdsAndTheAppsLabelInAnyLanguage() {
        assertThat(decide(notResponding("System UI reagiert nicht")))
            .isEqualTo(dismissWith(ErrorDialogDecision.WAIT_ID, "System UI reagiert nicht"))
        assertThat(decide(notResponding("OpenHikes reagiert nicht")))
            .isInstanceOf(ErrorDialogVerdict.Fail::class.java)
    }

    @Test
    fun anErrorDialogWhoseTitleCannotBeReadFailsTheJourney() {
        val untitled = notResponding(title = "").filter { it.resourceId != ErrorDialogDecision.TITLE_ID }

        assertThat(decide(untitled)).isInstanceOf(ErrorDialogVerdict.Fail::class.java)
        assertThat(decide(notResponding(title = " "))).isInstanceOf(ErrorDialogVerdict.Fail::class.java)
    }

    @Test
    fun theAppNamedInAnotherLanguagesWordOrderOrByItsProcessFailsTheJourney() {
        // A right-to-left language puts the label after the words, wrapped in direction marks.
        assertThat(decide(notResponding("⁨OpenHikes⁩ אינה מגיבה")))
            .isInstanceOf(ErrorDialogVerdict.Fail::class.java)
        // A process Android has no label for is named by itself.
        assertThat(decide(keepsStopping("$APP_PACKAGE has stopped")))
            .isInstanceOf(ErrorDialogVerdict.Fail::class.java)
    }

    @Test
    fun anotherAppWhoseLabelHoldsTheAppsCannotBeToldApartAndFailsTheJourney() {
        assertThat(decide(notResponding("OpenHikes Companion isn't responding")))
            .isInstanceOf(ErrorDialogVerdict.Fail::class.java)
    }

    @Test
    fun aTitleCutShortFailsTheJourney() {
        assertThat(decide(notResponding("Open… isn't responding"))).isInstanceOf(ErrorDialogVerdict.Fail::class.java)
        assertThat(decide(notResponding("Open... isn't responding"))).isInstanceOf(ErrorDialogVerdict.Fail::class.java)
    }

    @Test
    fun twoErrorDialogsAtOnceFailTheJourneyAsATapCouldLandOnTheAppsOwn() {
        // Both have a Wait of the same id; the first title read need not be the dialog tapped.
        val systemUiAndApp = notResponding("System UI isn't responding") + notResponding("OpenHikes isn't responding")
        val systemUiAndLauncher = notResponding("System UI isn't responding") + keepsStopping("Launcher keeps stopping")

        assertThat(decide(systemUiAndApp)).isInstanceOf(ErrorDialogVerdict.Fail::class.java)
        assertThat(decide(systemUiAndLauncher)).isInstanceOf(ErrorDialogVerdict.Fail::class.java)
        // Another dialog of the system's beside the error dialog: whose is which cannot be told.
        assertThat(decide(notResponding("System UI isn't responding") + title("Allow USB debugging?")))
            .isInstanceOf(ErrorDialogVerdict.Fail::class.java)
    }

    @Test
    fun anErrorDialogWithNoButtonThatClosesItFailsTheJourney() {
        val nodes = listOf(title("Launcher isn't responding"), WindowNode("android:id/aerr_report", "Send feedback"))

        assertThat(decide(nodes)).isInstanceOf(ErrorDialogVerdict.Fail::class.java)
    }

    @Test
    fun anythingElseIsLeftAlone() {
        assertThat(decide(emptyList())).isEqualTo(ErrorDialogVerdict.Ignore)
        // Another dialog of the system's, with a title but none of the error dialog's buttons.
        assertThat(decide(listOf(title("Allow USB debugging?")))).isEqualTo(ErrorDialogVerdict.Ignore)
        // The same ids outside the system's own window are not its error dialog.
        assertThat(decide(notResponding("System UI isn't responding"), windowPackage = APP_PACKAGE))
            .isEqualTo(ErrorDialogVerdict.Ignore)
        assertThat(decide(notResponding("System UI isn't responding"), windowPackage = null))
            .isEqualTo(ErrorDialogVerdict.Ignore)
    }

    private fun decide(nodes: List<WindowNode>, windowPackage: String? = ErrorDialogDecision.SYSTEM_PACKAGE) =
        ErrorDialogDecision.decide(windowPackage, nodes, appLabel = APP_LABEL, appPackage = APP_PACKAGE)

    private fun dismissWith(buttonId: String, title: String) = ErrorDialogVerdict.Dismiss(buttonId, title)

    private fun notResponding(title: String) = listOf(
        title(title),
        WindowNode(ErrorDialogDecision.CLOSE_ID, "Close app"),
        WindowNode(ErrorDialogDecision.WAIT_ID, "Wait")
    )

    private fun keepsStopping(title: String) = listOf(
        title(title),
        WindowNode("android:id/aerr_app_info", "App info"),
        WindowNode(ErrorDialogDecision.CLOSE_ID, "Close app")
    )

    private fun title(text: String) = WindowNode(ErrorDialogDecision.TITLE_ID, text)

    private companion object {
        const val APP_PACKAGE = "app.openhikes"
        const val APP_LABEL = "OpenHikes"
    }
}
