package app.openhikes.core.data

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.StoredWeatherReading
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WeatherAlertOrigin
import app.openhikes.core.model.WeatherAlertSession
import app.openhikes.core.model.WeatherAlertSeverity
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherPollingPolicy
import app.openhikes.core.testing.FakeWeatherAlertSource
import app.openhikes.core.testing.FakeWeatherPlaceNameSource
import app.openhikes.core.testing.FakeWeatherReadingSource
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.WeatherTestFixtures
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidWeatherAlertNotifierTest {
    private lateinit var context: Application
    private lateinit var notificationManager: NotificationManager

    private val thumsee = WeatherTestFixtures.THUMSEE_COORDINATE
    private val walkedHike = HikeId("walked")
    private val clock = TestClock(Instant.ofEpochMilli(WeatherTestFixtures.DEFAULT_NOW_MILLIS))

    private val appLink = object : WeatherAlertAppLink {
        val intents = mutableMapOf<String, PendingIntent>()
        val opened = mutableListOf<OpenedWeatherWarning>()
        override val smallIcon: Int = android.R.drawable.star_on

        override fun openIntent(warning: OpenedWeatherWarning): PendingIntent {
            opened += warning
            return intents.getOrPut(warning.id) {
                PendingIntent.getActivity(context, intents.size, Intent(), PendingIntent.FLAG_IMMUTABLE)
            }
        }
    }

    private class InMemoryReadingStore : WeatherReadingStore {
        private var stored: StoredWeatherReading? = null
        override suspend fun load(): StoredWeatherReading? = stored
        override suspend fun save(reading: StoredWeatherReading) {
            stored = reading
        }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        notificationManager = context.getSystemService(NotificationManager::class.java)
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(notificationManager).setNotificationsEnabled(true)
    }

    private fun notifier(
        settingsRepository: UserSettingsRepository = FakeUserSettingsRepository(
            UserSettings(hikeRemindersEnabled = true)
        ),
        launchConfig: LaunchConfig = LaunchConfig.Production,
        notifierContext: Context = context
    ) = AndroidWeatherAlertNotifier(
        context = notifierContext,
        userSettingsRepository = settingsRepository,
        launchConfigHolder = LaunchConfigHolder(launchConfig),
        appLink = appLink,
        clock = clock
    )

    /** Settings whose first read waits for [heldRead]; later reads answer at once. */
    private class HeldFirstRead(heldRead: CompletableDeferred<UserSettings>) {
        var readCount = 0
        val settings: Flow<UserSettings> = flow {
            readCount += 1
            emit(if (readCount == 1) heldRead.await() else UserSettings(hikeRemindersEnabled = true))
        }
    }

    /** Runs [onRead] the first time the notifier reads the notification permission. */
    private class ControlledSystemReads(base: Context, private val onRead: () -> Unit) : ContextWrapper(base) {
        var reads = 0
        override fun checkPermission(permission: String, pid: Int, uid: Int): Int {
            if (permission == Manifest.permission.POST_NOTIFICATIONS) {
                reads += 1
                if (reads == 1) onRead()
            }
            return super.checkPermission(permission, pid, uid)
        }
    }

    private fun postedAlert() =
        shadowOf(notificationManager).getNotification(AndroidWeatherAlertNotifier.NOTIFICATION_ID)

    /** How `NotificationCompat` marks a silent one: only the summary of its group alerts, and it has none. */
    private fun Notification.isSilent() = group != null && groupAlertBehavior == Notification.GROUP_ALERT_SUMMARY

    private fun repository(
        scope: CoroutineScope,
        warnings: FakeWeatherAlertSource,
        alertNotifier: WeatherAlertNotifier
    ): DefaultWeatherRepository {
        val forecast = FakeWeatherReadingSource {
            WeatherTestFixtures.snapshot(nowEpochMillis = clock.nowEpochMillis(), alerts = WeatherAlerts.Unavailable)
        }
        return DefaultWeatherRepository(
            readingSource = AlertingWeatherReadingSource(forecast, warnings, clock),
            placeNameSource = FakeWeatherPlaceNameSource(),
            readingStore = InMemoryReadingStore(),
            alertNotifier = alertNotifier,
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            clock = clock,
            appScope = scope,
            policy = WeatherPollingPolicy.Standard
        )
    }

    private fun warning(alert: WeatherAlertSummary, placeName: String? = "Boulder") =
        OpenedWeatherWarning(alert, WeatherAlertOrigin(thumsee, clock.nowEpochMillis()), placeName)

    private fun storm(id: String = "storm-1") = WeatherTestFixtures.severeAlert(
        id = id,
        severity = WeatherAlertSeverity.SEVERE,
        source = "NWS Boulder CO"
    )

    private fun millisIn(time: Duration): Long = clock.nowEpochMillis() + time.toMillis()

    private fun TestScope.poll(repo: DefaultWeatherRepository) {
        clock.advanceBy(Duration.ofMinutes(2))
        repo.refreshNow()
        runCurrent()
    }

    @Test
    fun newlyCreatedChannelPostsAlert() = runTest {
        assertThat(notificationManager.getNotificationChannel(WeatherAlertChannel.ID)).isNull()

        val delivered = notifier().notifySevereAlert(warning(storm()))

        assertThat(delivered).isTrue()
        val channel = notificationManager.getNotificationChannel(WeatherAlertChannel.ID)
        assertThat(channel).isNotNull()
        assertThat(channel.importance).isEqualTo(NotificationManager.IMPORTANCE_HIGH)
        val posted = shadowOf(notificationManager).getNotification(AndroidWeatherAlertNotifier.NOTIFICATION_ID)
        assertThat(posted).isNotNull()
        assertThat(posted.channelId).isEqualTo(WeatherAlertChannel.ID)
    }

    @Test
    fun aTapOpensTheAppOnThatWarningAndDismissesTheNotification() = runTest {
        notifier().notifySevereAlert(warning(storm("storm-1")))
        val first = postedAlert()
        notifier().notifySevereAlert(warning(storm("storm-2")))

        assertThat(first.contentIntent).isEqualTo(appLink.intents.getValue("storm-1"))
        assertThat(postedAlert().contentIntent).isEqualTo(appLink.intents.getValue("storm-2"))
        // Everything the forecast needs travels with the tap.
        assertThat(appLink.opened).containsExactly(warning(storm("storm-1")), warning(storm("storm-2"))).inOrder()
        assertThat(postedAlert().flags and Notification.FLAG_AUTO_CANCEL).isNotEqualTo(0)
    }

    @Test
    fun theWholeTextCanBeReadByExpandingTheNotification() = runTest {
        val longest = WeatherTestFixtures.severeAlert(
            summary = "Severe Thunderstorm Warning with damaging winds and very large hail ".repeat(2).trim(),
            source = "National Weather Service Hastings Nebraska"
        )
        notifier().notifySevereAlert(warning(longest))

        val posted = postedAlert()
        assertThat(posted.extras.getString(Notification.EXTRA_TEMPLATE))
            .isEqualTo(Notification.BigTextStyle::class.java.name)
        assertThat(posted.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())
            .isEqualTo("${longest.summary} (${longest.source})\nBoulder")
    }

    @Test
    fun aLongTrailNameIsShortenedSoTheWarningIsReadWhole() = runTest {
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        notifier().notifySevereAlert(warning(storm(), placeName = "a".repeat(39) + family + "b".repeat(80)))

        val text = postedAlert().extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()
        assertThat(text).isEqualTo("${storm().summary} (${storm().source})\n" + "a".repeat(39) + family + "…")
    }

    @Test
    fun aWithdrawnWarningLeavesTheTray() = runTest {
        notifier().notifySevereAlert(warning(storm()))
        assertThat(postedAlert()).isNotNull()

        // Another process's notifier reaches it as well.
        notifier().withdraw()

        assertThat(postedAlert()).isNull()
    }

    @Test
    fun theNotificationTimesOutWhenItsWarningEnds() = runTest {
        val ending = warning(storm().copy(endsAtEpochMillis = millisIn(Duration.ofHours(1))))
        clock.advanceBy(Duration.ofMinutes(10))

        notifier().notifySevereAlert(ending)

        assertThat(postedAlert().timeoutAfter).isEqualTo(Duration.ofMinutes(50).toMillis())
    }

    @Test
    fun aWarningWithNoEndTimesOutADayAfterItsCheckAndOneListedPastItsEndWithin30Minutes() = runTest {
        notifier().notifySevereAlert(warning(storm().copy(endsAtEpochMillis = null)))
        assertThat(postedAlert().timeoutAfter).isEqualTo(Duration.ofDays(1).toMillis())

        listOf(clock.nowEpochMillis(), millisIn(Duration.ofHours(-1))).forEach { end ->
            notifier().notifySevereAlert(warning(storm().copy(endsAtEpochMillis = end)))

            assertThat(postedAlert().timeoutAfter).isEqualTo(Duration.ofMinutes(30).toMillis())
        }
    }

    @Test
    fun aWarningThatIsOverIsNotPostedWithoutATimeout() = runTest {
        val ending = warning(storm().copy(endsAtEpochMillis = millisIn(Duration.ofHours(1))))
        clock.advanceBy(Duration.ofHours(1))

        assertThat(notifier().notifySevereAlert(ending)).isFalse()
        assertThat(postedAlert()).isNull()
    }

    @Test
    fun anUpdatedWarningTakesOverItsNotificationQuietlyWithItsOwnEnd() = runTest {
        notifier().notifySevereAlert(warning(storm().copy(endsAtEpochMillis = millisIn(Duration.ofHours(1)))))
        assertThat(postedAlert().isSilent()).isFalse()
        val extended = warning(storm("storm-2").copy(endsAtEpochMillis = millisIn(Duration.ofHours(3))))
        clock.advanceBy(Duration.ofMinutes(30))

        // Another process's notifier reaches it as well.
        notifier().update(extended)

        assertThat(postedAlert().timeoutAfter).isEqualTo(Duration.ofMinutes(150).toMillis())
        // Silent even where Android takes it for a new one, dismissed just before.
        assertThat(postedAlert().isSilent()).isTrue()
        assertThat(postedAlert().contentIntent).isEqualTo(appLink.intents.getValue("storm-2"))

        // An upgrade announced later rings, and goes by its own end.
        notifier().notifySevereAlert(warning(storm("storm-3").copy(endsAtEpochMillis = millisIn(Duration.ofHours(1)))))
        assertThat(postedAlert().timeoutAfter).isEqualTo(Duration.ofHours(1).toMillis())
        assertThat(postedAlert().isSilent()).isFalse()
    }

    @Test
    fun anUpdatedWarningNeverBringsADismissedNotificationBack() = runTest {
        notifier().notifySevereAlert(warning(storm()))
        notificationManager.cancel(AndroidWeatherAlertNotifier.NOTIFICATION_ID)

        notifier().update(warning(storm("storm-2")))

        assertThat(postedAlert()).isNull()
    }

    @Test
    fun theNotificationLooksLikeTheOtherHikeNotifications() = runTest {
        notifier().notifySevereAlert(warning(storm()))

        assertThat(postedAlert().smallIcon.resId).isEqualTo(appLink.smallIcon)
        assertThat(postedAlert().visibility).isEqualTo(Notification.VISIBILITY_PUBLIC)
    }

    @Test
    fun blockedChannelDoesNotSpendPassAndReenablingPostsOnce() = runTest {
        notificationManager.createNotificationChannel(
            NotificationChannel(
                WeatherAlertChannel.ID,
                "Severe Weather Alerts",
                NotificationManager.IMPORTANCE_NONE
            )
        )
        val warnings = FakeWeatherAlertSource()
        warnings.answer(WeatherAlerts.Active(listOf(storm())))
        val repo = repository(backgroundScope, warnings, notifier())

        repo.updateAlertSession(WeatherAlertSession.Walking(walkedHike))
        repo.focusOnTrail(walkedHike, "Flatirons", listOf(thumsee))
        runCurrent()

        assertThat(shadowOf(notificationManager).getNotification(AndroidWeatherAlertNotifier.NOTIFICATION_ID)).isNull()
        assertThat(notificationManager.getNotificationChannel(WeatherAlertChannel.ID).importance)
            .isEqualTo(NotificationManager.IMPORTANCE_NONE)

        // Still blocked on a later poll: still quiet and pass still unspent.
        poll(repo)
        assertThat(shadowOf(notificationManager).getNotification(AndroidWeatherAlertNotifier.NOTIFICATION_ID)).isNull()

        // Re-enable the channel: next eligible poll posts once.
        notificationManager.getNotificationChannel(WeatherAlertChannel.ID).importance =
            NotificationManager.IMPORTANCE_HIGH
        poll(repo)
        assertThat(shadowOf(notificationManager).getNotification(AndroidWeatherAlertNotifier.NOTIFICATION_ID))
            .isNotNull()

        // Clear the tray and poll again while the same warning stands: subsequent checks stay quiet.
        notificationManager.cancel(AndroidWeatherAlertNotifier.NOTIFICATION_ID)
        poll(repo)
        poll(repo)
        assertThat(shadowOf(notificationManager).getNotification(AndroidWeatherAlertNotifier.NOTIFICATION_ID)).isNull()
    }

    @Test
    fun silentChannelIsNotTreatedAsBlocked() = runTest {
        notificationManager.createNotificationChannel(
            NotificationChannel(
                WeatherAlertChannel.ID,
                "Severe Weather Alerts",
                NotificationManager.IMPORTANCE_LOW
            )
        )

        val delivered = notifier().notifySevereAlert(warning(storm()))

        assertThat(delivered).isTrue()
        assertThat(notificationManager.getNotificationChannel(WeatherAlertChannel.ID).importance)
            .isEqualTo(NotificationManager.IMPORTANCE_LOW)
        assertThat(shadowOf(notificationManager).getNotification(AndroidWeatherAlertNotifier.NOTIFICATION_ID))
            .isNotNull()
    }

    @Test
    fun blockedChannelGroupRefusesDeliveryUntilUnblocked() = runTest {
        val group = NotificationChannelGroup("weather_group", "Weather").apply {
            ReflectionHelpers.setField(this, "mBlocked", true)
        }
        notificationManager.createNotificationChannelGroup(group)
        val channel = NotificationChannel(
            WeatherAlertChannel.ID,
            "Severe Weather Alerts",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            this.group = group.id
        }
        notificationManager.createNotificationChannel(channel)

        assertThat(notifier().notifySevereAlert(warning(storm()))).isFalse()
        assertThat(shadowOf(notificationManager).getNotification(AndroidWeatherAlertNotifier.NOTIFICATION_ID)).isNull()

        ReflectionHelpers.setField(group, "mBlocked", false)
        assertThat(notifier().notifySevereAlert(warning(storm()))).isTrue()
        assertThat(shadowOf(notificationManager).getNotification(AndroidWeatherAlertNotifier.NOTIFICATION_ID))
            .isNotNull()
    }

    @Test
    fun appWideNotificationDenialRefusesDeliveryWithoutSpendingPass() = runTest {
        shadowOf(notificationManager).setNotificationsEnabled(false)
        val warnings = FakeWeatherAlertSource()
        warnings.answer(WeatherAlerts.Active(listOf(storm())))
        val repo = repository(backgroundScope, warnings, notifier())

        repo.updateAlertSession(WeatherAlertSession.Walking(walkedHike))
        repo.focusOnTrail(walkedHike, "Flatirons", listOf(thumsee))
        runCurrent()
        assertThat(shadowOf(notificationManager).getNotification(AndroidWeatherAlertNotifier.NOTIFICATION_ID)).isNull()

        shadowOf(notificationManager).setNotificationsEnabled(true)
        poll(repo)
        assertThat(shadowOf(notificationManager).getNotification(AndroidWeatherAlertNotifier.NOTIFICATION_ID))
            .isNotNull()
    }

    @Test
    fun endingWalkWhileSettingsReadIsHeldSkipsStalePostAndKeepsMarkUnspent() = runTest {
        val heldRead = CompletableDeferred<UserSettings>()
        var readCount = 0
        val gatingSettings: Flow<UserSettings> = flow {
            readCount += 1
            if (readCount == 1) {
                emit(heldRead.await())
            } else {
                emit(UserSettings(hikeRemindersEnabled = true))
            }
        }
        val warnings = FakeWeatherAlertSource()
        warnings.answer(WeatherAlerts.Active(listOf(storm())))
        val repo = repository(
            scope = backgroundScope,
            warnings = warnings,
            alertNotifier = notifier(FakeUserSettingsRepository(settingsFlowOverride = gatingSettings))
        )

        repo.updateAlertSession(WeatherAlertSession.Walking(walkedHike))
        repo.focusOnTrail(walkedHike, "Flatirons", listOf(thumsee))
        runCurrent()
        assertThat(readCount).isEqualTo(1)
        assertThat(shadowOf(notificationManager).getNotification(AndroidWeatherAlertNotifier.NOTIFICATION_ID)).isNull()

        // End the walk while the settings read is still suspended, then release it.
        repo.updateAlertSession(WeatherAlertSession.Browsing)
        runCurrent()
        heldRead.complete(UserSettings(hikeRemindersEnabled = true))
        runCurrent()
        assertThat(shadowOf(notificationManager).getNotification(AndroidWeatherAlertNotifier.NOTIFICATION_ID)).isNull()

        // Starting the walk again while the warning still stands must still post (mark was not consumed).
        repo.updateAlertSession(WeatherAlertSession.Walking(walkedHike))
        runCurrent()
        assertThat(shadowOf(notificationManager).getNotification(AndroidWeatherAlertNotifier.NOTIFICATION_ID))
            .isNotNull()
    }

    @Test
    fun clearingWarningWhileSettingsReadIsHeldSkipsStalePostAndKeepsMarkUnspent() = runTest {
        val heldRead = CompletableDeferred<UserSettings>()
        var readCount = 0
        val gatingSettings: Flow<UserSettings> = flow {
            readCount += 1
            if (readCount == 1) {
                emit(heldRead.await())
            } else {
                emit(UserSettings(hikeRemindersEnabled = true))
            }
        }
        val warnings = FakeWeatherAlertSource()
        warnings.answer(WeatherAlerts.Active(listOf(storm())))
        val repo = repository(
            scope = backgroundScope,
            warnings = warnings,
            alertNotifier = notifier(FakeUserSettingsRepository(settingsFlowOverride = gatingSettings))
        )

        repo.updateAlertSession(WeatherAlertSession.Walking(walkedHike))
        repo.focusOnTrail(walkedHike, "Flatirons", listOf(thumsee))
        runCurrent()
        assertThat(readCount).isEqualTo(1)

        // Clear the warning while the settings read is suspended, then release it.
        warnings.answer(WeatherAlerts.Clear)
        poll(repo)
        heldRead.complete(UserSettings(hikeRemindersEnabled = true))
        runCurrent()
        assertThat(shadowOf(notificationManager).getNotification(AndroidWeatherAlertNotifier.NOTIFICATION_ID)).isNull()

        // If the warning returns on a later poll, it must still notify (mark was not consumed).
        warnings.answer(WeatherAlerts.Active(listOf(storm())))
        poll(repo)
        assertThat(shadowOf(notificationManager).getNotification(AndroidWeatherAlertNotifier.NOTIFICATION_ID))
            .isNotNull()
    }

    @Test
    fun restartingSameTrailWhileSettingsReadIsHeldPostsOnceForTheNewWalk() = runTest {
        val heldRead = CompletableDeferred<UserSettings>()
        val reads = HeldFirstRead(heldRead)
        val warnings = FakeWeatherAlertSource()
        warnings.answer(WeatherAlerts.Active(listOf(storm())))
        val repo = repository(
            scope = backgroundScope,
            warnings = warnings,
            alertNotifier = notifier(FakeUserSettingsRepository(settingsFlowOverride = reads.settings))
        )

        repo.updateAlertSession(WeatherAlertSession.Walking(walkedHike))
        repo.focusOnTrail(walkedHike, "Flatirons", listOf(thumsee))
        runCurrent()
        assertThat(reads.readCount).isEqualTo(1)

        // End the walk and start the same trail again before the first walk's read returns.
        repo.updateAlertSession(WeatherAlertSession.Browsing)
        runCurrent()
        repo.updateAlertSession(WeatherAlertSession.Walking(walkedHike))
        runCurrent()
        assertThat(postedAlert()).isNull()

        // The first walk's attempt is stale; the new walk announces the warning once, on its own pass.
        heldRead.complete(UserSettings(hikeRemindersEnabled = true))
        runCurrent()
        assertThat(reads.readCount).isEqualTo(2)
        assertThat(postedAlert()).isNotNull()

        notificationManager.cancel(AndroidWeatherAlertNotifier.NOTIFICATION_ID)
        poll(repo)
        assertThat(postedAlert()).isNull()
    }

    @Test
    fun walkEndAndAllClearDuringTheSystemReadCannotSlipBetweenCheckAndPost() = runTest {
        val warnings = FakeWeatherAlertSource()
        warnings.answer(WeatherAlerts.Active(listOf(storm())))
        lateinit var repo: DefaultWeatherRepository
        var postedBeforeRead = true
        val systemReads = ControlledSystemReads(context) {
            postedBeforeRead = postedAlert() != null
            warnings.answer(WeatherAlerts.Clear)
            repo.refreshNow()
            repo.updateAlertSession(WeatherAlertSession.Browsing)
        }
        repo = repository(backgroundScope, warnings, notifier(notifierContext = systemReads))

        repo.updateAlertSession(WeatherAlertSession.Walking(walkedHike))
        repo.focusOnTrail(walkedHike, "Flatirons", listOf(thumsee))
        runCurrent()

        // The post was checked and made in one step; the walk end and all-clear asked for meanwhile
        // only took effect after it, so the post was for a warning that still stood.
        assertThat(systemReads.reads).isEqualTo(1)
        assertThat(postedBeforeRead).isFalse()
        assertThat(postedAlert()).isNotNull()

        // That pass was spent by a real post: the next walk under the same warning stays quiet.
        notificationManager.cancel(AndroidWeatherAlertNotifier.NOTIFICATION_ID)
        warnings.answer(WeatherAlerts.Active(listOf(storm())))
        repo.updateAlertSession(WeatherAlertSession.Walking(walkedHike))
        poll(repo)
        assertThat(postedAlert()).isNull()
    }

    @Test
    fun walkEndQueuedBehindAReleasedSettingsReadSkipsThePost() = runTest {
        val heldRead = CompletableDeferred<UserSettings>()
        val reads = HeldFirstRead(heldRead)
        val warnings = FakeWeatherAlertSource()
        warnings.answer(WeatherAlerts.Active(listOf(storm())))
        val systemReads = ControlledSystemReads(context) {}
        val repo = repository(
            scope = backgroundScope,
            warnings = warnings,
            alertNotifier = notifier(
                FakeUserSettingsRepository(settingsFlowOverride = reads.settings),
                notifierContext = systemReads
            )
        )

        repo.updateAlertSession(WeatherAlertSession.Walking(walkedHike))
        repo.focusOnTrail(walkedHike, "Flatirons", listOf(thumsee))
        runCurrent()

        heldRead.complete(UserSettings(hikeRemindersEnabled = true))
        repo.updateAlertSession(WeatherAlertSession.Browsing)
        runCurrent()

        assertThat(systemReads.reads).isEqualTo(0)
        assertThat(postedAlert()).isNull()
    }
}
