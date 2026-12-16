package app.openhikes.core.testing.android

import android.content.Context
import app.openhikes.core.location.JunctionCueFormatter
import app.openhikes.core.location.JunctionSpeechPrompt
import app.openhikes.core.location.JunctionVoice
import app.openhikes.core.model.JunctionSpeechStatus
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Recording [JunctionVoice] fake capturing spoken junction warnings without touching Android TTS.
 */
@Singleton
class FakeJunctionVoice : JunctionVoice {
    private val context: Context?

    @Inject
    constructor(@ApplicationContext context: Context) {
        this.context = context
    }

    constructor() {
        this.context = null
    }

    private val utterances = ArrayList<String>()
    private val statusFlow = MutableStateFlow(JunctionSpeechStatus.IDLE)

    override val speechStatus: StateFlow<JunctionSpeechStatus> = statusFlow.asStateFlow()

    val spokenMessages: List<String>
        get() = utterances.toList()

    var stopCount: Int = 0
        private set

    var dropPendingCount: Int = 0
        private set

    var retryCount: Int = 0
        private set

    var localeChangeCount: Int = 0
        private set

    var nextRetryStatus: JunctionSpeechStatus = JunctionSpeechStatus.READY

    fun setSpeechStatus(status: JunctionSpeechStatus) {
        statusFlow.value = status
    }

    override fun speak(prompt: JunctionSpeechPrompt) {
        if (statusFlow.value.isUnavailable) return
        if (statusFlow.value == JunctionSpeechStatus.IDLE) {
            statusFlow.value = JunctionSpeechStatus.READY
        }
        val text = context?.let { JunctionCueFormatter.formatSpokenPrompt(it, prompt) }
            ?: JunctionCueFormatter.formatFallbackPrompt(prompt)
        utterances.add(text)
    }

    override fun dropPendingCues() {
        dropPendingCount += 1
    }

    override fun stopSpeaking() {
        stopCount += 1
    }

    override fun release() {
        statusFlow.value = JunctionSpeechStatus.IDLE
    }

    override fun retry() {
        retryCount += 1
        statusFlow.value = nextRetryStatus
    }

    override fun resetRetryBudget() {
        if (statusFlow.value == JunctionSpeechStatus.UNSUPPORTED_LANGUAGE) {
            statusFlow.value = JunctionSpeechStatus.IDLE
        }
    }

    override fun onLocaleChanged() {
        localeChangeCount += 1
    }

    fun clear() {
        utterances.clear()
        stopCount = 0
        dropPendingCount = 0
        retryCount = 0
        localeChangeCount = 0
        nextRetryStatus = JunctionSpeechStatus.READY
        statusFlow.value = JunctionSpeechStatus.IDLE
    }
}
