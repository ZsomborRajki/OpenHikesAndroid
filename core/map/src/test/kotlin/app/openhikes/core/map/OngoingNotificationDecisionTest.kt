package app.openhikes.core.map

import app.openhikes.releasetest.AppRecordingNotification
import app.openhikes.releasetest.OngoingNotificationDecision
import app.openhikes.releasetest.OngoingNotificationVerdict
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OngoingNotificationDecisionTest {
    @Test
    fun acceptsOrdinaryOngoingForegroundNotificationOnApi35WithoutPromotion() {
        val dump = notificationDump(
            pkg = APP_PACKAGE,
            id = AppRecordingNotification.NOTIFICATION_ID,
            channel = AppRecordingNotification.CHANNEL_ID,
            flagsHex = "62",
            requestPromoted = false
        )

        val verdict = check(dump, apiLevel = 35)

        assertThat(verdict).isEqualTo(OngoingNotificationVerdict.Valid)
    }

    @Test
    fun rejectsPromotedExtraOnApi35() {
        val dump = notificationDump(
            pkg = APP_PACKAGE,
            id = AppRecordingNotification.NOTIFICATION_ID,
            channel = AppRecordingNotification.CHANNEL_ID,
            flagsHex = "62",
            requestPromoted = true
        )

        val verdict = check(dump, apiLevel = 35)

        assertThat(verdict).isInstanceOf(OngoingNotificationVerdict.Invalid::class.java)
        assertThat((verdict as OngoingNotificationVerdict.Invalid).reason).contains("API 35")
    }

    @Test
    fun rejectsPromotedFlagOnApi35() {
        val dump = notificationDump(
            pkg = APP_PACKAGE,
            id = AppRecordingNotification.NOTIFICATION_ID,
            channel = AppRecordingNotification.CHANNEL_ID,
            flagsHex = "0x40062",
            requestPromoted = false
        )

        val verdict = check(dump, apiLevel = 35)

        assertThat(verdict).isInstanceOf(OngoingNotificationVerdict.Invalid::class.java)
    }

    @Test
    fun acceptsOngoingNotificationOnApi36And37WithoutRequiringPromotion() {
        val unpromotedDump = notificationDump(
            pkg = APP_PACKAGE,
            id = AppRecordingNotification.NOTIFICATION_ID,
            channel = AppRecordingNotification.CHANNEL_ID,
            flagsHex = "62",
            requestPromoted = false
        )
        val promotedDump = notificationDump(
            pkg = APP_PACKAGE,
            id = AppRecordingNotification.NOTIFICATION_ID,
            channel = AppRecordingNotification.CHANNEL_ID,
            flagsHex = "40062",
            requestPromoted = true
        )

        assertThat(check(unpromotedDump, apiLevel = 36)).isEqualTo(OngoingNotificationVerdict.Valid)
        assertThat(check(unpromotedDump, apiLevel = 37)).isEqualTo(OngoingNotificationVerdict.Valid)
        assertThat(check(promotedDump, apiLevel = 37)).isEqualTo(OngoingNotificationVerdict.Valid)
    }

    @Test
    fun rejectsMissingOrNonForegroundNotification() {
        val nonForeground = notificationDump(
            pkg = APP_PACKAGE,
            id = AppRecordingNotification.NOTIFICATION_ID,
            channel = AppRecordingNotification.CHANNEL_ID,
            flagsHex = "2",
            requestPromoted = false
        )

        assertThat(check("", apiLevel = 35)).isInstanceOf(OngoingNotificationVerdict.Invalid::class.java)
        assertThat(check(nonForeground, apiLevel = 37)).isInstanceOf(OngoingNotificationVerdict.Invalid::class.java)
    }

    private fun check(dump: String, apiLevel: Int): OngoingNotificationVerdict = OngoingNotificationDecision.check(
        dumpsysOutput = dump,
        packageName = APP_PACKAGE,
        notificationId = AppRecordingNotification.NOTIFICATION_ID,
        channelId = AppRecordingNotification.CHANNEL_ID,
        apiLevel = apiLevel
    )

    private fun notificationDump(
        pkg: String,
        id: Int,
        channel: String,
        flagsHex: String,
        requestPromoted: Boolean
    ): String = """
        Notification List:
          NotificationRecord(0x12345678: pkg=$pkg user=UserHandle{0} id=$id tag=null score=0)
            uid=10234 userId=0
            notification=Notification(channel=$channel shortcut=null contentView=null vibrate=null sound=null flags=$flagsHex color=0x00000000 category=navigation vis=PUBLIC)
            extras={
              android.title=String (Morning Hike)
              android.requestPromotedOngoing=Boolean ($requestPromoted)
            }
    """.trimIndent()

    private companion object {
        const val APP_PACKAGE = "app.openhikes"
    }
}
