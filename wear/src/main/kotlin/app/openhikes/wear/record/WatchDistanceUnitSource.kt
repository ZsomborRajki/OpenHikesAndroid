package app.openhikes.wear.record

import android.content.Context
import android.icu.util.LocaleData
import android.icu.util.ULocale
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchDistanceUnit
import app.openhikes.core.model.WatchPhoneSettings
import app.openhikes.wear.link.KeptPhoneSetting
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.trail.WatchTrailRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.runningReduce
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The one unit the watch shows distances, climbs and speeds in: of its own hike, the phone's, the kept
 * trails and the one followed, on its screens, tile, watch face and notifications, and as TalkBack
 * reads them. The watch has no setting of its own: it takes the phone's.
 *
 * What the watch shows is held in meters, and whatever draws a figure asks here. The unit a reading or
 * a trail came with is never drawn: it only stands in as [PhoneDistanceUnitSource] says.
 */
interface WatchDistanceUnitSource {
    /** The unit now; `null` only until this process has read what it kept of the phone's. */
    val unit: StateFlow<DistanceUnit?>

    /** The unit once what was kept has been read, for a surface that is drawn once for each ask. */
    suspend fun settled(): DistanceUnit = unit.filterNotNull().first()

    /** The unit for whoever cannot wait: that of the watch's region until what was kept has been read. */
    fun current(): DistanceUnit = unit.value ?: regionUnit()
}

/** The unit the watch's own region measures in: miles in the United States, Liberia and Myanmar. */
private fun regionUnit(): DistanceUnit =
    if (LocaleData.getMeasurementSystem(ULocale.getDefault()) == LocaleData.MeasurementSystem.US) {
        DistanceUnit.IMPERIAL
    } else {
        DistanceUnit.METRIC
    }

/**
 * The phone's unit as its settings message last gave it, kept through a restart in [unitFile]. Until
 * the phone has given one there, the unit it last named otherwise ([WatchDistanceUnit.ofPhone]), and
 * [regionUnit] on a watch that has never heard from a phone. What a reading named is remembered for
 * this run only, so a restart goes by the kept trails.
 *
 * The tile, the watch face and the notifications wait for [unit] as Android waits for them, so it
 * waits for no other message being handled, nor for the link: a unit in the settings counts at once.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class PhoneDistanceUnitSource internal constructor(
    private val unitFile: File,
    trails: WatchTrailRepository,
    phone: PhoneRecordingRepository,
    ioDispatcher: CoroutineDispatcher,
    scope: CoroutineScope
) : KeptPhoneSetting<DistanceUnit?>(ioDispatcher, scope),
    WatchDistanceUnitSource {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        trails: WatchTrailRepository,
        phone: PhoneRecordingRepository,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        @ApplicationScope scope: CoroutineScope
    ) : this(File(context.noBackupFilesDir, UNIT_FILE), trails, phone, ioDispatcher, scope)

    override val unit: StateFlow<DistanceUnit?> = setting().flatMapLatest { told ->
        // The kept trails count only while the phone's settings have not said, and are read for that.
        // The shelf is waited for, not the load: a trail that arrives holds that until its receipt is sent.
        if (told == null) {
            trails.load()
            withTimeoutOrNull(TRAILS_WAIT_MILLIS) { trails.shelf.filterNotNull().first() }
        }
        val lastReading = phone.state.map { WatchDistanceUnit.saidBy(it.held?.recording) }
            .runningReduce { last, now -> now ?: last }
        combine(trails.shelf, lastReading) { shelf, reading ->
            WatchDistanceUnit.ofPhone(told, reading, shelf?.trails.orEmpty()) ?: regionUnit()
        }
    }.stateIn(scope, SharingStarted.Eagerly, initialValue = null)

    override fun readFrom(settings: WatchPhoneSettings): DistanceUnit? = settings.distanceUnit

    override fun readKept(): DistanceUnit? = try {
        unitFile.readText().let { kept -> DistanceUnit.entries.firstOrNull { it.name == kept } }
    } catch (_: IOException) {
        // Mostly no file: the phone has not said.
        null
    }

    /** Moved into place whole, so a process that dies meanwhile leaves the old unit or the new one. */
    override fun keep(value: DistanceUnit?) {
        if (value == null) return
        val staging = File("${unitFile.path}.tmp")
        staging.writeText(value.name)
        Files.move(staging.toPath(), unitFile.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    private companion object {
        const val UNIT_FILE = "phone-distance-unit"

        /** Longer than a disk takes. Trails read later still count, and their unit redraws what was drawn. */
        const val TRAILS_WAIT_MILLIS = 1_000L
    }
}
