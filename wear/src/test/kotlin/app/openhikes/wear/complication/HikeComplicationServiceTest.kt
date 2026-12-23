package app.openhikes.wear.complication

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.os.DeadObjectException
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.LongTextComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceService
import androidx.wear.watchface.complications.datasource.ComplicationDataTimeline
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import app.openhikes.core.common.HikeClock
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.TestClock
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.record.FakeWatchDistanceUnitSource
import app.openhikes.wear.record.WatchRecordingFixtures
import app.openhikes.wear.record.WatchRecordingState
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class HikeComplicationServiceTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val units = FakeWatchDistanceUnitSource(DistanceUnit.IMPERIAL)

    @Test
    fun theServiceIsCreatedThroughHiltsBaseClass() {
        assertThat(HikeComplicationService().javaClass.superclass?.simpleName)
            .isEqualTo("Hilt_HikeComplicationService")
    }

    private fun TestScope.service(watch: WatchRecordingState) = HikeComplicationService().also {
        val time = TestClock(WatchRecordingFixtures.START_MILLIS)
        it.clock = HikeClock(time)
        it.units = units
        it.glances = WatchGlances(
            PhoneRecordingRepository(FakeWearableMessageLink(), time, backgroundScope),
            MutableStateFlow(watch),
            MutableStateFlow(null),
            units,
            it.clock
        )
        ReflectionHelpers.callInstanceMethod<Unit>(
            ContextWrapper::class.java,
            it,
            "attachBaseContext",
            ReflectionHelpers.ClassParameter.from(Context::class.java, context)
        )
    }

    @Test
    fun aFaceIsAnsweredWithTheHikeAndWithTheWayIntoTheAppAfterIt() = runTest {
        val recording = service(WatchRecordingFixtures.active(distanceMeters = 5_430.0))
            .answer(ComplicationRequest(1, ComplicationType.SHORT_TEXT, false))

        val hike = recording.timelineEntries.single().complicationData as ShortTextComplicationData
        val after = recording.defaultComplicationData as ShortTextComplicationData
        val now = Instant.ofEpochMilli(WatchRecordingFixtures.START_MILLIS)
        assertThat(hike.text.getTextAt(context.resources, now).toString()).isEqualTo("3.4\u00A0mi")
        assertThat(after.text.getTextAt(context.resources, now).toString()).isEqualTo("Hike")
    }

    @Test
    fun aFaceIsAnsweredWithNothingUnderWayAndWithAShapeNotOffered() = runTest {
        val service = service(WatchRecordingState.Idle())

        for (type in listOf(ComplicationType.SHORT_TEXT, ComplicationType.LONG_TEXT, ComplicationType.RANGED_VALUE)) {
            val answer = service.answer(ComplicationRequest(1, type, false))
            assertThat(answer.defaultComplicationData.type).isEqualTo(type)
            assertThat(answer.timelineEntries).isEmpty()
        }
        val image = service(WatchRecordingFixtures.active())
            .answer(ComplicationRequest(1, ComplicationType.SMALL_IMAGE, false))
        assertThat(image.defaultComplicationData.type).isEqualTo(ComplicationType.NO_DATA)
        assertThat(image.timelineEntries).isEmpty()
    }

    /** The app may be recording a hike, which must not end because of a watch face. */
    @Test
    fun aSystemThatIsGoneBeforeTheAnswerDoesNotCloseTheApp() = runTest {
        var sent = 0
        val service = service(WatchRecordingState.Idle())
        service.mainDispatcher = StandardTestDispatcher(testScheduler)

        service.onComplicationRequest(
            ComplicationRequest(1, ComplicationType.SHORT_TEXT, false),
            object : ComplicationDataSourceService.ComplicationRequestListener {
                override fun onComplicationData(complicationData: ComplicationData?) = Unit

                override fun onComplicationDataTimeline(complicationDataTimeline: ComplicationDataTimeline?) {
                    sent += 1
                    throw DeadObjectException()
                }
            }
        )
        advanceUntilIdle()

        assertThat(sent).isEqualTo(1)
    }

    @Test
    fun thePreviewIsInTheHikersUnit() = runTest {
        val preview = service(WatchRecordingState.Idle()).getPreviewData(ComplicationType.LONG_TEXT)

        val text = (preview as LongTextComplicationData).text
        assertThat(text.getTextAt(context.resources, Instant.EPOCH).toString())
            .isEqualTo("3.4\u00A0mi · 1:05")
    }

    @Test
    fun watchFacesFindItAndOnlyTheSystemCanBindIt() {
        val request = Intent("android.support.wearable.complications.ACTION_COMPLICATION_UPDATE_REQUEST")
            .setPackage(context.packageName)
        val service = context.packageManager.queryIntentServices(request, 0).single().serviceInfo

        assertThat(service.name).isEqualTo(HikeComplicationService::class.java.name)
        assertThat(service.exported).isTrue()
        assertThat(service.permission)
            .isEqualTo("com.google.android.wearable.permission.BIND_COMPLICATION_PROVIDER")
    }

    /** No schedule: it would start the app all day long. */
    @Test
    fun itOffersThreeShapesAndIsAskedOnlyWhenTheAppSaysSo() {
        val component = ComponentName(context, HikeComplicationService::class.java)
        val metaData = context.packageManager.getServiceInfo(component, PackageManager.GET_META_DATA).metaData

        assertThat(metaData.getString("android.support.wearable.complications.SUPPORTED_TYPES")?.split(","))
            .containsExactly("SHORT_TEXT", "LONG_TEXT", "RANGED_VALUE")
        assertThat(metaData.getInt("android.support.wearable.complications.UPDATE_PERIOD_SECONDS", -1)).isEqualTo(0)
    }
}
