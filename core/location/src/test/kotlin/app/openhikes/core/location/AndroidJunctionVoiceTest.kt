package app.openhikes.core.location

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.JunctionCue
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.core.model.JunctionSpeechStatus
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AndroidJunctionVoiceTest {
    private lateinit var context: Context
    private lateinit var launchConfigHolder: LaunchConfigHolder
    private lateinit var factory: FakeJunctionSpeechBackendFactory
    private var preferredLocales: List<Locale> = listOf(Locale.US)
    private lateinit var voice: AndroidJunctionVoice

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production)
        factory = FakeJunctionSpeechBackendFactory()
        preferredLocales = listOf(Locale.US)
        voice = AndroidJunctionVoice(
            context = context,
            launchConfigHolder = launchConfigHolder,
            backendFactory = factory,
            appLocaleProvider = AppLocaleProvider { preferredLocales }
        )
    }

    @Test
    fun prepareAndSpeakTransitionIdleToInitializingToReadyAndFlushLatestPendingPrompt() {
        val usVoice = installedVoice("en-us-offline", Locale.US)
        factory.voicesProvider = { setOf(usVoice) }

        assertThat(voice.speechStatus.value).isEqualTo(JunctionSpeechStatus.IDLE)

        voice.prepare()
        assertThat(voice.speechStatus.value).isEqualTo(JunctionSpeechStatus.INITIALIZING)
        assertThat(factory.createdBackends).hasSize(1)

        // While starting late, only the newest pending cue should be retained.
        voice.speak(JunctionSpeechPrompt.WarningsEnabled)
        voice.speak(
            JunctionSpeechPrompt.Cue(
                cue = JunctionCue(junctionIndex = 0, maneuver = JunctionManeuver.KEEP_LEFT, metersAhead = 120.0),
                distanceUnit = DistanceUnit.METRIC
            )
        )
        assertThat(factory.allSpokenCalls).isEmpty()

        factory.createdBackends.single().completeInit(TextToSpeech.SUCCESS)

        assertThat(voice.speechStatus.value).isEqualTo(JunctionSpeechStatus.READY)
        assertThat(factory.allSpokenCalls.map { it.text }).containsExactly("Keep left at the fork in 120 meters")
        assertThat(factory.allSpokenCalls.single().voice).isEqualTo(usVoice)
    }

    @Test
    fun initFailuresReleaseEngineRetryWithinBoundAndRecoverOnExplicitRetry() {
        val usVoice = installedVoice("en-us-offline", Locale.US)
        factory.voicesProvider = { setOf(usVoice) }

        // Fail 3 consecutive automatic attempts: each failed engine must be shut down.
        repeat(AndroidJunctionVoice.MAX_ATTEMPTS) { attempt ->
            if (attempt == 0) {
                voice.prepare()
            } else {
                voice.speak(JunctionSpeechPrompt.WarningsEnabled)
            }
            val backend = factory.createdBackends[attempt]
            backend.completeInit(TextToSpeech.ERROR)
            assertThat(backend.stopCount).isEqualTo(1)
            assertThat(backend.shutdownCount).isEqualTo(1)
            assertThat(voice.speechStatus.value).isEqualTo(JunctionSpeechStatus.FAILED)
        }

        // Bounded retry stops automatic spin-ups after MAX_ATTEMPTS failures.
        voice.speak(JunctionSpeechPrompt.WarningsEnabled)
        assertThat(factory.createdBackends).hasSize(AndroidJunctionVoice.MAX_ATTEMPTS)
        assertThat(voice.speechStatus.value).isEqualTo(JunctionSpeechStatus.FAILED)

        // Explicit retry resets the failure budget and recovers once TTS succeeds.
        voice.retry()
        assertThat(voice.speechStatus.value).isEqualTo(JunctionSpeechStatus.INITIALIZING)
        assertThat(factory.createdBackends).hasSize(AndroidJunctionVoice.MAX_ATTEMPTS + 1)
        factory.createdBackends.last().completeInit(TextToSpeech.SUCCESS)
        assertThat(voice.speechStatus.value).isEqualTo(JunctionSpeechStatus.READY)
    }

    @Test
    fun speakAndAsyncUtteranceFailuresReleaseEngineAndBoundRecoveryRetries() {
        val usVoice = installedVoice("en-us-offline", Locale.US)
        factory.voicesProvider = { setOf(usVoice) }
        factory.autoInitStatuses = ArrayDeque(
            listOf(
                TextToSpeech.SUCCESS,
                TextToSpeech.SUCCESS,
                TextToSpeech.SUCCESS,
                TextToSpeech.SUCCESS,
                TextToSpeech.SUCCESS
            )
        )

        // Sync speak error #1 shuts down backend #0 and marks FAILED.
        voice.prepare()
        val backend0 = factory.createdBackends[0]
        backend0.queuedSpeakResults.addLast(TextToSpeech.ERROR)
        voice.speak(JunctionSpeechPrompt.WarningsEnabled)
        assertThat(backend0.shutdownCount).isEqualTo(1)
        assertThat(voice.speechStatus.value).isEqualTo(JunctionSpeechStatus.FAILED)

        // Automatic retry via speak() succeeds on backend #1, and onStart resets failure budget.
        voice.speak(JunctionSpeechPrompt.WarningsEnabled)
        val backend1 = factory.createdBackends[1]
        assertThat(voice.speechStatus.value).isEqualTo(JunctionSpeechStatus.READY)
        assertThat(backend1.spokenCalls).hasSize(1)
        val utterance1 = backend1.spokenCalls.single().utteranceId
        backend1.triggerUtteranceStart(utterance1)
        backend1.triggerUtteranceDone(utterance1)

        // Failure #1: Async UtteranceProgressListener.onError shuts down backend #1 and marks FAILED.
        voice.speak(JunctionSpeechPrompt.WarningsEnabled)
        val utterance1b = backend1.spokenCalls.last().utteranceId
        backend1.triggerUtteranceError(utterance1b)
        assertThat(backend1.shutdownCount).isEqualTo(1)
        assertThat(voice.speechStatus.value).isEqualTo(JunctionSpeechStatus.FAILED)

        // Stale async callback after failure does not alter state again.
        backend1.triggerUtteranceError(utterance1b)
        assertThat(backend1.shutdownCount).isEqualTo(1)

        // Failures #2 and #3 exhaust auto-retries until explicit retry().
        voice.speak(JunctionSpeechPrompt.WarningsEnabled)
        val backend2 = factory.createdBackends[2]
        backend2.throwOnNextSpeak = true
        voice.speak(JunctionSpeechPrompt.WarningsEnabled)
        assertThat(backend2.shutdownCount).isEqualTo(1)

        voice.speak(JunctionSpeechPrompt.WarningsEnabled)
        val backend3 = factory.createdBackends[3]
        backend3.queuedSpeakResults.addLast(TextToSpeech.ERROR)
        voice.speak(JunctionSpeechPrompt.WarningsEnabled)
        assertThat(backend3.shutdownCount).isEqualTo(1)
        assertThat(voice.speechStatus.value).isEqualTo(JunctionSpeechStatus.FAILED)

        // Exceeded MAX_ATTEMPTS speak failures -> no auto-create on further speak().
        voice.speak(JunctionSpeechPrompt.WarningsEnabled)
        assertThat(factory.createdBackends).hasSize(4)

        voice.retry()
        assertThat(factory.createdBackends).hasSize(5)
        assertThat(voice.speechStatus.value).isEqualTo(JunctionSpeechStatus.READY)
    }

    @Test
    fun unsupportedLanguageIsReportedExplicitlyAndHonorsPerAppLanguageSwitch() {
        val usVoice = installedVoice("en-us", Locale.US)
        val networkDeVoice = installedVoice("de-de-net", Locale.GERMANY, isNetworkRequired = true)
        val offlineDeVoice = installedVoice("de-de-off", Locale.GERMANY, isNetworkRequired = false)
        val notInstalledFrVoice = installedVoice("fr-fr-missing", Locale.FRANCE, isInstalled = false)
        factory.voicesProvider = { setOf(usVoice, networkDeVoice, offlineDeVoice, notInstalledFrVoice) }
        factory.autoInitStatuses = ArrayDeque(listOf(TextToSpeech.SUCCESS))

        preferredLocales = listOf(Locale.FRANCE)
        voice.prepare()
        assertThat(voice.speechStatus.value).isEqualTo(JunctionSpeechStatus.UNSUPPORTED_LANGUAGE)

        voice.speak(
            JunctionSpeechPrompt.Cue(
                cue = JunctionCue(0, JunctionManeuver.TURN_LEFT, metersAhead = 100.0),
                distanceUnit = DistanceUnit.METRIC
            )
        )
        assertThat(factory.allSpokenCalls).isEmpty()

        // Switching per-app locale to German (de-AT) matches offline de-DE voice + German text + German meters.
        preferredLocales = listOf(Locale.forLanguageTag("de-AT"))
        voice.onLocaleChanged()
        assertThat(voice.speechStatus.value).isEqualTo(JunctionSpeechStatus.READY)

        voice.speak(
            JunctionSpeechPrompt.Cue(
                cue = JunctionCue(0, JunctionManeuver.KEEP_LEFT, metersAhead = 120.0),
                distanceUnit = DistanceUnit.METRIC
            )
        )
        val spoken = factory.allSpokenCalls.single()
        assertThat(spoken.voice).isEqualTo(offlineDeVoice)
        assertThat(spoken.text).isEqualTo("120 Meter bis zur Gabelung: Halte dich links")
    }

    @Test
    fun swedishUsesSwedishSpeechWithAMatchingInstalledVoice() {
        val swedishVoice = installedVoice("sv-se", Locale.forLanguageTag("sv-SE"))
        factory.voicesProvider = { setOf(installedVoice("en-us", Locale.US), swedishVoice) }
        factory.autoInitStatuses = ArrayDeque(listOf(TextToSpeech.SUCCESS))
        preferredLocales = listOf(Locale.forLanguageTag("sv-FI"))
        voice.prepare()

        assertThat(voice.speechStatus.value).isEqualTo(JunctionSpeechStatus.READY)
        voice.speak(
            JunctionSpeechPrompt.Cue(
                cue = JunctionCue(0, JunctionManeuver.TURN_RIGHT, metersAhead = 100.0),
                distanceUnit = DistanceUnit.METRIC
            )
        )
        val spoken = factory.allSpokenCalls.single()
        assertThat(spoken.voice).isEqualTo(swedishVoice)
        assertThat(spoken.text).isEqualTo("Om 100 meter: sväng höger i korsningen")
    }

    @Test
    fun unsupportedDeviceLocaleFallsBackToEnglishSentenceUnitsAndVoiceTogether() {
        val koVoice = installedVoice("ko-kr", Locale.KOREA)
        val gbVoice = installedVoice("en-gb", Locale.UK)
        factory.voicesProvider = { setOf(koVoice, gbVoice) }
        factory.autoInitStatuses = ArrayDeque(listOf(TextToSpeech.SUCCESS))

        preferredLocales = listOf(Locale.KOREA)
        voice.prepare()
        assertThat(voice.speechStatus.value).isEqualTo(JunctionSpeechStatus.READY)

        voice.speak(
            JunctionSpeechPrompt.Cue(
                cue = JunctionCue(0, JunctionManeuver.TURN_RIGHT, metersAhead = 121.92),
                distanceUnit = DistanceUnit.IMPERIAL
            )
        )
        val spoken = factory.allSpokenCalls.single()
        assertThat(spoken.voice).isEqualTo(gbVoice)
        assertThat(spoken.text).isEqualTo("Turn right at the junction in 400 feet")
    }

    @Test
    fun japaneseFirstMatchesJapaneseSentenceUnitsAndVoice() {
        val japanese = installedVoice("ja-jp", Locale.JAPAN)
        val german = installedVoice("de-de", Locale.GERMANY)
        factory.voicesProvider = { setOf(japanese, german) }
        factory.autoInitStatuses = ArrayDeque(listOf(TextToSpeech.SUCCESS))
        preferredLocales = listOf(Locale.JAPAN, Locale.GERMANY)
        voice.prepare()
        assertThat(voice.speechStatus.value).isEqualTo(JunctionSpeechStatus.READY)

        voice.speak(
            JunctionSpeechPrompt.Cue(
                cue = JunctionCue(0, JunctionManeuver.KEEP_LEFT, metersAhead = 120.0),
                distanceUnit = DistanceUnit.METRIC
            )
        )
        val spoken = factory.allSpokenCalls.single()
        assertThat(spoken.voice).isEqualTo(japanese)
        assertThat(spoken.text).isEqualTo("120 メートル先の分かれ道で左に進んでください")
    }

    @Test
    fun portugueseRegionFallbackAlignsSentenceCatalogUnitsAndVoiceDialect() {
        val ptBrVoice = installedVoice("pt-br", Locale.forLanguageTag("pt-BR"))
        factory.voicesProvider = { setOf(ptBrVoice) }
        factory.autoInitStatuses = ArrayDeque(listOf(TextToSpeech.SUCCESS))

        preferredLocales = listOf(Locale.forLanguageTag("pt-PT"))
        voice.prepare()
        assertThat(voice.speechStatus.value).isEqualTo(JunctionSpeechStatus.READY)

        voice.speak(
            JunctionSpeechPrompt.Cue(
                cue = JunctionCue(0, JunctionManeuver.KEEP_RIGHT, metersAhead = null),
                distanceUnit = DistanceUnit.METRIC
            )
        )
        val spoken = factory.allSpokenCalls.single()
        assertThat(spoken.voice).isEqualTo(ptBrVoice)
        assertThat(spoken.text).isEqualTo("Mantenha-se à direita na bifurcação")
    }

    @Test
    fun dropsPendingCuesAndIgnoresLateInitCompletionAfterReleaseOrDrop() {
        val usVoice = installedVoice("en-us", Locale.US)
        factory.voicesProvider = { setOf(usVoice) }

        voice.prepare()
        val backend0 = factory.createdBackends[0]
        voice.speak(
            JunctionSpeechPrompt.Cue(
                cue = JunctionCue(0, JunctionManeuver.TURN_LEFT, metersAhead = 100.0),
                distanceUnit = DistanceUnit.METRIC
            )
        )
        voice.dropPendingCues()
        backend0.completeInit(TextToSpeech.SUCCESS)
        assertThat(voice.speechStatus.value).isEqualTo(JunctionSpeechStatus.READY)
        assertThat(factory.allSpokenCalls).isEmpty()

        // Releasing while initializing shuts down both initializing engine and stale late callback.
        voice.release()
        assertThat(backend0.shutdownCount).isEqualTo(1)
        assertThat(voice.speechStatus.value).isEqualTo(JunctionSpeechStatus.IDLE)

        voice.prepare()
        val backend1 = factory.createdBackends[1]
        voice.speak(JunctionSpeechPrompt.WarningsEnabled)
        voice.release()
        backend1.completeInit(TextToSpeech.SUCCESS)
        assertThat(backend1.shutdownCount).isAtLeast(1)
        assertThat(factory.allSpokenCalls).isEmpty()
    }

    private fun installedVoice(
        name: String,
        locale: Locale,
        isNetworkRequired: Boolean = false,
        isInstalled: Boolean = true
    ): JunctionSpeechVoice = JunctionSpeechVoice(
        name = name,
        locale = locale,
        isNetworkConnectionRequired = isNetworkRequired,
        isInstalled = isInstalled,
        quality = Voice.QUALITY_NORMAL,
        latency = Voice.LATENCY_NORMAL
    )
}
