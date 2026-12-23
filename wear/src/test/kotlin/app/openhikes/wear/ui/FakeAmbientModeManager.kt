package app.openhikes.wear.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.wear.compose.foundation.AmbientMode
import androidx.wear.compose.foundation.AmbientModeManager
import kotlinx.coroutines.awaitCancellation

/** The wrist going down and up, and the once-a-minute tick in between, as a test says. */
internal class FakeAmbientModeManager(initial: AmbientMode = AmbientMode.Interactive) : AmbientModeManager {
    private val listeners = mutableListOf<() -> Unit>()

    override var currentAmbientMode: AmbientMode by mutableStateOf(initial)

    val ambientTickListenerCount: Int
        get() = listeners.size

    override suspend fun withAmbientTick(block: () -> Unit): Nothing {
        listeners += block
        try {
            awaitCancellation()
        } finally {
            listeners -= block
        }
    }

    fun enterAmbient() {
        currentAmbientMode = AmbientMode.Ambient(
            isBurnInProtectionRequired = true,
            isLowBitAmbientSupported = false
        )
    }

    fun enterInteractive() {
        currentAmbientMode = AmbientMode.Interactive
    }

    fun dispatchAmbientTick() {
        listeners.toList().forEach { it() }
    }
}
