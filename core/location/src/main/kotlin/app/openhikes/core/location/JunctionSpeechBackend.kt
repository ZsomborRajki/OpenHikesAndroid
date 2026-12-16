package app.openhikes.core.location

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.Locale

internal data class JunctionSpeechVoice(
    val name: String,
    val locale: Locale,
    val isNetworkConnectionRequired: Boolean,
    val isInstalled: Boolean,
    val quality: Int = Voice.QUALITY_NORMAL,
    val latency: Int = Voice.LATENCY_NORMAL
)

internal interface JunctionUtteranceListener {
    fun onStart(utteranceId: String)

    fun onDone(utteranceId: String)

    fun onError(utteranceId: String)

    fun onStop(utteranceId: String)
}

internal interface JunctionSpeechBackend {
    fun availableVoices(): Set<JunctionSpeechVoice>

    fun isLanguageAvailable(locale: Locale): Int

    fun setVoice(voice: JunctionSpeechVoice): Int

    fun setLanguage(locale: Locale): Int

    fun setAudioAttributes(attributes: AudioAttributes): Int

    fun setUtteranceListener(listener: JunctionUtteranceListener?)

    fun speak(text: String, queueMode: Int, utteranceId: String): Int

    fun stop(): Int

    fun shutdown()
}

internal fun interface JunctionSpeechBackendFactory {
    fun create(context: Context, onInit: (backend: JunctionSpeechBackend, status: Int) -> Unit): JunctionSpeechBackend
}

internal object AndroidTextToSpeechBackendFactory : JunctionSpeechBackendFactory {
    override fun create(
        context: Context,
        onInit: (backend: JunctionSpeechBackend, status: Int) -> Unit
    ): JunctionSpeechBackend = AndroidTextToSpeechBackend(context, onInit)

    fun defaultNavigationAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
}

private class AndroidTextToSpeechBackend(
    context: Context,
    private val onInit: (backend: JunctionSpeechBackend, status: Int) -> Unit
) : JunctionSpeechBackend {
    private val audioManager: AudioManager? = context.getSystemService(AudioManager::class.java)
    private val focusLock = Any()
    private var activeFocusRequest: AudioFocusRequest? = null
    private var currentAttributes: AudioAttributes = AndroidTextToSpeechBackendFactory.defaultNavigationAttributes()

    @Volatile
    private var listener: JunctionUtteranceListener? = null

    @Volatile
    private var tts: TextToSpeech? = null

    init {
        var earlyStatus: Int? = null
        var constructed = false
        val created = TextToSpeech(context) { status ->
            if (constructed) {
                onInit(this, status)
            } else {
                earlyStatus = status
            }
        }
        created.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    utteranceId?.let { listener?.onStart(it) }
                }

                override fun onDone(utteranceId: String?) {
                    abandonAudioFocus()
                    utteranceId?.let { listener?.onDone(it) }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    abandonAudioFocus()
                    utteranceId?.let { listener?.onError(it) }
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    abandonAudioFocus()
                    utteranceId?.let { listener?.onError(it) }
                }

                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    abandonAudioFocus()
                    utteranceId?.let { listener?.onStop(it) }
                }
            }
        )
        tts = created
        constructed = true
        earlyStatus?.let { status -> onInit(this, status) }
    }

    override fun availableVoices(): Set<JunctionSpeechVoice> {
        val rawVoices = runCatching { tts?.voices }.getOrNull().orEmpty()
        return rawVoices.mapTo(LinkedHashSet(rawVoices.size)) { voice ->
            val features = voice.features.orEmpty()
            JunctionSpeechVoice(
                name = voice.name,
                locale = voice.locale,
                isNetworkConnectionRequired = voice.isNetworkConnectionRequired,
                isInstalled = TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in features,
                quality = voice.quality,
                latency = voice.latency
            )
        }
    }

    override fun isLanguageAvailable(locale: Locale): Int =
        runCatching { tts?.isLanguageAvailable(locale) }.getOrNull() ?: TextToSpeech.LANG_NOT_SUPPORTED

    override fun setVoice(voice: JunctionSpeechVoice): Int {
        val engine = tts
        val match = engine?.let { active ->
            runCatching { active.voices }.getOrNull()
                ?.firstOrNull { it.name == voice.name && it.locale == voice.locale }
        }
        return if (engine != null && match != null) {
            runCatching { engine.setVoice(match) }.getOrElse { TextToSpeech.ERROR }
        } else {
            TextToSpeech.ERROR
        }
    }

    override fun setLanguage(locale: Locale): Int =
        runCatching { tts?.setLanguage(locale) }.getOrNull() ?: TextToSpeech.LANG_NOT_SUPPORTED

    override fun setAudioAttributes(attributes: AudioAttributes): Int {
        currentAttributes = attributes
        return runCatching { tts?.setAudioAttributes(attributes) }.getOrNull() ?: TextToSpeech.ERROR
    }

    override fun setUtteranceListener(listener: JunctionUtteranceListener?) {
        this.listener = listener
    }

    override fun speak(text: String, queueMode: Int, utteranceId: String): Int {
        val engine = tts ?: return TextToSpeech.ERROR
        requestTransientDuckFocus()
        val result = runCatching {
            engine.speak(text, queueMode, null, utteranceId)
        }.getOrElse { TextToSpeech.ERROR }
        if (result != TextToSpeech.SUCCESS) {
            abandonAudioFocus()
        }
        return result
    }

    override fun stop(): Int {
        abandonAudioFocus()
        return runCatching { tts?.stop() }.getOrNull() ?: TextToSpeech.ERROR
    }

    override fun shutdown() {
        listener = null
        abandonAudioFocus()
        runCatching { tts?.shutdown() }
        tts = null
    }

    private fun requestTransientDuckFocus() {
        val manager = audioManager ?: return
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(currentAttributes)
            .setWillPauseWhenDucked(false)
            .build()
        synchronized(focusLock) {
            activeFocusRequest?.let { previous -> runCatching { manager.abandonAudioFocusRequest(previous) } }
            activeFocusRequest = request
            runCatching { manager.requestAudioFocus(request) }
        }
    }

    private fun abandonAudioFocus() {
        val manager = audioManager ?: return
        val request = synchronized(focusLock) {
            activeFocusRequest.also { activeFocusRequest = null }
        } ?: return
        runCatching { manager.abandonAudioFocusRequest(request) }
    }
}
