package app.openhikes.core.data

import android.app.LocaleManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.icu.number.NumberFormatter
import android.icu.util.MeasureUnit
import androidx.core.text.util.LocalePreferences
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.TemperatureUnit
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn

/** One observer for all readers, including a recording that outlives the activity. */
@Singleton
internal class RegionalUnitsSource(val changes: Flow<RegionalUnits>) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @ApplicationScope scope: CoroutineScope,
        @IoDispatcher dispatcher: CoroutineDispatcher
    ) : this(
        systemLocales(context)
            .map(::regionalUnits)
            .distinctUntilChanged()
            .flowOn(dispatcher)
            .shareIn(scope, SharingStarted.Lazily, replay = 1)
    )
}

/** An app language override changes the words, but the phone's region still governs measurements. */
private fun systemLocales(context: Context): Flow<Locale> = callbackFlow {
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            trySend(Unit)
        }
    }
    context.registerReceiver(receiver, IntentFilter(Intent.ACTION_LOCALE_CHANGED), Context.RECEIVER_NOT_EXPORTED)
    trySend(Unit)
    awaitClose { context.unregisterReceiver(receiver) }
}.map {
    context.getSystemService(LocaleManager::class.java)?.systemLocales?.get(0)
        ?: context.resources.configuration.locales[0]
}

internal fun regionalUnits(locale: Locale): RegionalUnits = RegionalUnits(
    distance = regionalDistanceUnit(locale),
    temperature = if (LocalePreferences.getTemperatureUnit(locale) == LocalePreferences.TemperatureUnit.FAHRENHEIT) {
        TemperatureUnit.FAHRENHEIT
    } else {
        TemperatureUnit.CELSIUS
    }
)

/**
 * Honor an explicit Android measurement system first. Otherwise ask ICU which unit the region
 * uses for a road distance, just as on iOS. Five kilometers is long enough to get miles or
 * kilometers instead of feet, yards or meters. No localized text needs to be parsed.
 */
private fun regionalDistanceUnit(locale: Locale): DistanceUnit = when (locale.getUnicodeLocaleType("ms").orEmpty()) {
    "metric" -> DistanceUnit.METRIC
    "ussystem", "uksystem" -> DistanceUnit.IMPERIAL
    else -> {
        val roadUnit = NumberFormatter.withLocale(locale)
            .unit(MeasureUnit.METER)
            .usage("road")
            .format(ROAD_DISTANCE_METERS)
            .outputUnit
        if (roadUnit == MeasureUnit.MILE) DistanceUnit.IMPERIAL else DistanceUnit.METRIC
    }
}

private const val ROAD_DISTANCE_METERS = 5_000L
