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
    private val focus = UtteranceAudioFocus(
        acquire = ::requestTransientDuckFocus,
        release = { request -> audioManager?.let { runCatching { it.abandonAudioFocusRequest(request) } } }
    )
    private var currentAttributes: AudioAttributes = AndroidTextToSpeechBackendFactory.defaultNavigationAttributes()

    @Volatile
    private var listener: JunctionUtteranceListener? = null

    @Volatile
    private var tts: TextToSpeech? = null

    init {
        val handoff = EngineInitHandoff { status -> onInit(this, status) }
        val created = TextToSpeech(context, handoff::deliver)
        created.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    utteranceId?.let { listener?.onStart(it) }
                }

                override fun onDone(utteranceId: String?) {
                    focus.releaseFor(utteranceId)
                    utteranceId?.let { listener?.onDone(it) }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    focus.releaseFor(utteranceId)
                    utteranceId?.let { listener?.onError(it) }
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    focus.releaseFor(utteranceId)
                    utteranceId?.let { listener?.onError(it) }
                }

                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    focus.releaseFor(utteranceId)
                    utteranceId?.let { listener?.onStop(it) }
                }
            }
        )
        tts = created
        handoff.markConstructed()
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
        focus.acquireFor(utteranceId)
        val result = runCatching {
            engine.speak(text, queueMode, null, utteranceId)
        }.getOrElse { TextToSpeech.ERROR }
        if (result != TextToSpeech.SUCCESS) {
            focus.releaseFor(utteranceId)
        }
        return result
    }

    override fun stop(): Int {
        focus.releaseAll()
        return runCatching { tts?.stop() }.getOrNull() ?: TextToSpeech.ERROR
    }

    override fun shutdown() {
        listener = null
        focus.releaseAll()
        runCatching { tts?.shutdown() }
        tts = null
    }

    private fun requestTransientDuckFocus(): AudioFocusRequest? {
        val manager = audioManager ?: return null
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(currentAttributes)
            .setWillPauseWhenDucked(false)
            .build()
        runCatching { manager.requestAudioFocus(request) }
        return request
    }
}

/**
 * Hands the engine's init status to its owner only once the backend is fully built.
 *
 * `TextToSpeech` reports a bind failure synchronously from its constructor, but a normal start
 * on the main thread, which can race the constructing thread. Both sides go through one lock so
 * the status is delivered exactly once and never lost between the two threads.
 */
internal class EngineInitHandoff(private val onInit: (status: Int) -> Unit) {
    private val lock = Any()
    private var constructed = false
    private var earlyStatus: Int? = null

    fun deliver(status: Int) {
        val deliverNow = synchronized(lock) {
            if (!constructed) earlyStatus = status
            constructed
        }
        if (deliverNow) onInit(status)
    }

    fun markConstructed() {
        val early = synchronized(lock) {
            constructed = true
            earlyStatus.also { earlyStatus = null }
        }
        early?.let(onInit)
    }
}

/**
 * Holds transient audio focus for the one utterance that asked for it.
 *
 * Speaking with `QUEUE_FLUSH` makes the engine report `onStop` for the utterance it cut off after
 * the new one has already taken focus; only the utterance that owns the focus may give it back,
 * so a late callback for a flushed or stale utterance never un-ducks other audio mid-cue.
 */
internal class UtteranceAudioFocus<T : Any>(private val acquire: () -> T?, private val release: (T) -> Unit) {
    private val lock = Any()
    private var owner: String? = null
    private var held: T? = null

    fun acquireFor(utteranceId: String) {
        val previous = synchronized(lock) {
            val replaced = held
            held = acquire()
            owner = utteranceId
            replaced
        }
        previous?.let(release)
    }

    fun releaseFor(utteranceId: String?) {
        val released = synchronized(lock) {
            if (utteranceId == null || utteranceId != owner) return
            takeLocked()
        }
        released?.let(release)
    }

    fun releaseAll() {
        val released = synchronized(lock) { takeLocked() }
        released?.let(release)
    }

    private fun takeLocked(): T? {
        val taken = held
        held = null
        owner = null
        return taken
    }
}
