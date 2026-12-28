package app.openhikes.quicksettings

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import app.openhikes.MainActivity
import app.openhikes.core.location.HikeReminderResumeScreen
import app.openhikes.core.location.withOutingTarget
import app.openhikes.core.model.LiveUpdateActionTarget
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Trusted in-process commands issued only by [HikeRecordingTileService], by the launcher shortcuts
 * in `res/xml/shortcuts.xml` and by *Resume* on a hike reminder, through the non-exported
 * [QuickSettingsCommandActivity] trampoline, so exported deep links on [MainActivity] can never
 * trigger recording start/stop actions from untrusted apps.
 *
 * A launcher starts a shortcut as OpenHikes itself, which is what lets it reach the non-exported
 * trampoline; no other app can. [START_RECORDING] and [OPEN_TRAIL_MAKER] wire values are therefore
 * also spelled out in `shortcuts.xml`.
 */
enum class QuickSettingsCommand(val wireValue: String) {
    START_RECORDING("start_recording"),
    STOP_DISCARD_PROMPT("stop_discard_prompt"),
    OPEN_SAVE_RETRY("open_save_retry"),

    /** Shows a failed start or stop that has no save to retry. */
    OPEN_RECORDING_FAILURE("open_recording_failure"),

    /** Opens the recording screen, which says a stopped recording was kept rather than saved. */
    SHOW_KEPT_RECORDING("show_kept_recording"),
    WALK_END_CONFLICT("walk_end_conflict"),
    OPEN_TRAIL_MAKER("open_trail_maker"),

    /** Resumes the recording or walk a hike reminder was about, and shows it: see [HikeReminderResumeScreen]. */
    RESUME_REMINDED("resume_reminded");

    /** Only these tile requests wait for a particular session before taking map focus. */
    val needsMatchingRecording: Boolean
        get() = this == STOP_DISCARD_PROMPT || this == OPEN_SAVE_RETRY

    companion object {
        fun fromWireValue(value: String?): QuickSettingsCommand? = entries.firstOrNull { it.wireValue == value }
    }
}

/** A command on its way to [MainActivity], with the outing it is about when it names one. */
data class PendingQuickSettingsCommand(
    val sequence: Long,
    val command: QuickSettingsCommand,
    val target: LiveUpdateActionTarget? = null
)

/**
 * In-memory trusted handoff between [QuickSettingsCommandActivity] and [MainActivity].
 */
@Singleton
class QuickSettingsCommandRelay @Inject constructor() {
    private val pendingState = MutableStateFlow<PendingQuickSettingsCommand?>(null)

    val pendingCommand: StateFlow<PendingQuickSettingsCommand?> = pendingState.asStateFlow()

    fun post(command: QuickSettingsCommand, target: LiveUpdateActionTarget? = null) {
        pendingState.update { current ->
            PendingQuickSettingsCommand(sequence = (current?.sequence ?: 0L) + 1L, command = command, target = target)
        }
    }

    fun consume(sequence: Long): PendingQuickSettingsCommand? {
        val current = pendingState.value
        return if (current != null && current.sequence == sequence) {
            pendingState.value = null
            current
        } else {
            null
        }
    }

    fun clear() {
        pendingState.value = null
    }
}

/**
 * Non-exported trampoline Activity targeted by the immutable [android.app.PendingIntent]s of the Quick
 * Settings tile and of *Resume* on a hike reminder, and by the static launcher shortcuts.
 *
 * Brings [MainActivity] into the foreground (establishing while-in-use location foreground-service
 * eligibility on Android 16+) and posts the validated [QuickSettingsCommand] into the in-process
 * [QuickSettingsCommandRelay].
 *
 * Its empty task affinity matters for the shortcuts: a launcher starts a static shortcut with
 * `FLAG_ACTIVITY_CLEAR_TASK`, which would otherwise clear the hiker's open screens along with it.
 */
@AndroidEntryPoint
class QuickSettingsCommandActivity : ComponentActivity() {
    @Inject
    lateinit var commandRelay: QuickSettingsCommandRelay

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val command = QuickSettingsCommand.fromWireValue(intent?.getStringExtra(EXTRA_COMMAND))
        if (command != null) {
            commandRelay.post(command, target = intent?.let { HikeReminderResumeScreen.targetOf(it) })
            val launchMain = Intent(this, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                )
            }
            startActivity(launchMain)
        }
        finish()
    }

    companion object {
        const val EXTRA_COMMAND = "app.openhikes.quicksettings.extra.COMMAND"

        fun createIntent(
            context: Context,
            command: QuickSettingsCommand,
            target: LiveUpdateActionTarget? = null
        ): Intent = Intent(context, QuickSettingsCommandActivity::class.java).apply {
            putExtra(EXTRA_COMMAND, command.wireValue)
            if (target != null) withOutingTarget(target)
        }
    }
}
