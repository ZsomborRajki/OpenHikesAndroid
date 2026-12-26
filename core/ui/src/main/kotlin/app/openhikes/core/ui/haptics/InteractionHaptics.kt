package app.openhikes.core.ui.haptics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.mapNotNull

/** What the hiker just did. Android supplies the effect and honours the system touch feedback setting. */
enum class InteractionHaptic(val type: HapticFeedbackType) {
    CHOICE_CHANGED(HapticFeedbackType.SegmentTick),
    TARGET_HIT(HapticFeedbackType.ContextClick),
    PIN_DROPPED(HapticFeedbackType.LongPress),
    MOVED(HapticFeedbackType.GestureEnd),
    SNAPPED(HapticFeedbackType.GestureThresholdActivate),
    SUCCEEDED(HapticFeedbackType.Confirm),
    FAILED(HapticFeedbackType.Reject)
}

/**
 * For a gesture whose owner alone knows if it landed, or work that finishes after the tap.
 * Each screen keeps its own last cue, apart from the state it draws. Two identical hits are
 * distinct, but the one already there when the screen starts is history, even after rotation.
 */
class InteractionHaptics {
    private class Cue(val haptic: InteractionHaptic)

    private val latest = MutableStateFlow<Cue?>(null)
    val changes: Flow<InteractionHaptic> = latest.drop(1).mapNotNull { it?.haptic }

    fun signal(haptic: InteractionHaptic) {
        latest.value = Cue(haptic)
    }
}

/** Reuse an existing piece of state when only a gesture can set it, and ignore clearing it. */
fun <T> StateFlow<T>.hapticsOnChange(haptic: InteractionHaptic): Flow<InteractionHaptic> =
    drop(1).mapNotNull { if (it != null) haptic else null }

@Composable
fun InteractionHapticsEffect(haptics: Flow<InteractionHaptic>) {
    HapticsEffect(haptics) { it.type }
}

/** Collect afresh on each start. The window and the system feedback stay in the composition. */
@Composable
fun <T> HapticsEffect(haptics: Flow<T>, type: (T) -> HapticFeedbackType) {
    val currentType by rememberUpdatedState(type)
    val feedback = LocalHapticFeedback.current
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(haptics, feedback, owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            haptics.collect { feedback.performHapticFeedback(currentType(it)) }
        }
    }
}

/** Answer the choice itself, so restoring the selection or tapping it again is silent. */
@Composable
fun <T> withChoiceHaptics(selected: T?, onSelect: (T) -> Unit): (T) -> Unit {
    val feedback = LocalHapticFeedback.current
    return { choice ->
        if (choice != selected) feedback.performHapticFeedback(InteractionHaptic.CHOICE_CHANGED.type)
        onSelect(choice)
    }
}

/** The two switches between the home lists, in both the sheet and the side panel. */
@Composable
fun withToggleHaptics(isOn: Boolean, onToggle: () -> Unit): () -> Unit {
    val feedback = LocalHapticFeedback.current
    return {
        feedback.performHapticFeedback(if (isOn) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn)
        onToggle()
    }
}
