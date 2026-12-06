package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HikeReminderModelsTest {
    @Test
    fun reminderKindsHaveUniqueStorageKeysAndNotificationIds() {
        val keys = HikeReminderKind.entries.map { it.storageKey }
        val ids = HikeReminderKind.entries.map { it.notificationId }
        assertThat(keys).containsNoDuplicates()
        assertThat(ids).containsNoDuplicates()

        for (kind in HikeReminderKind.entries) {
            assertThat(HikeReminderKind.fromStorageKey(kind.storageKey)).isEqualTo(kind)
        }
        assertThat(HikeReminderKind.fromStorageKey("unknown")).isNull()
        assertThat(HikeReminderKind.fromStorageKey(null)).isNull()
    }

    @Test
    fun reminderUrgencyActionsAndRelevanceLadderMatchPolicy() {
        assertThat(HikeReminderKind.LEFT_THE_TRAIL.urgency).isEqualTo(HikeReminderUrgency.HIGH_SAFETY)
        assertThat(HikeReminderKind.AFTER_DARK.urgency).isEqualTo(HikeReminderUrgency.HIGH_SAFETY)
        assertThat(HikeReminderKind.LONG_AUTO_PAUSE.urgency).isEqualTo(HikeReminderUrgency.STANDARD)
        assertThat(HikeReminderKind.PAUSE_RECORDING.urgency).isEqualTo(HikeReminderUrgency.STANDARD)
        assertThat(HikeReminderKind.RESUME_RECORDING.urgency).isEqualTo(HikeReminderUrgency.STANDARD)
        assertThat(HikeReminderKind.RESUME_WALK.urgency).isEqualTo(HikeReminderUrgency.STANDARD)

        assertThat(HikeReminderKind.LEFT_THE_TRAIL.action).isNull()
        assertThat(HikeReminderKind.AFTER_DARK.action).isNull()
        assertThat(HikeReminderKind.LONG_AUTO_PAUSE.action).isNull()
        assertThat(HikeReminderKind.PAUSE_RECORDING.action).isEqualTo(HikeReminderAction.PAUSE)
        assertThat(HikeReminderKind.RESUME_RECORDING.action).isEqualTo(HikeReminderAction.RESUME)
        assertThat(HikeReminderKind.RESUME_WALK.action).isEqualTo(HikeReminderAction.RESUME)

        assertThat(HikeReminderKind.LEFT_THE_TRAIL.relevanceScore)
            .isGreaterThan(HikeReminderKind.AFTER_DARK.relevanceScore)
        assertThat(HikeReminderKind.AFTER_DARK.relevanceScore)
            .isGreaterThan(HikeReminderKind.RESUME_RECORDING.relevanceScore)
        assertThat(HikeReminderKind.RESUME_RECORDING.relevanceScore)
            .isEqualTo(HikeReminderKind.RESUME_WALK.relevanceScore)
        assertThat(HikeReminderKind.RESUME_RECORDING.relevanceScore)
            .isGreaterThan(HikeReminderKind.LONG_AUTO_PAUSE.relevanceScore)
        assertThat(HikeReminderKind.LONG_AUTO_PAUSE.relevanceScore)
            .isGreaterThan(HikeReminderKind.PAUSE_RECORDING.relevanceScore)

        assertThat(HikeReminderAction.fromWireValue("pause")).isEqualTo(HikeReminderAction.PAUSE)
        assertThat(HikeReminderAction.fromWireValue("resume")).isEqualTo(HikeReminderAction.RESUME)
        assertThat(HikeReminderAction.fromWireValue("stop")).isNull()
    }
}
