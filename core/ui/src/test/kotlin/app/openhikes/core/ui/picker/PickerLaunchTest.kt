package app.openhikes.core.ui.picker

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A picker opens where an app has it. Where none does, or Android refuses, the screen is told instead. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PickerLaunchTest {
    private val phone = shadowOf(ApplicationProvider.getApplicationContext<Application>())
    private val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
    private val answers = mutableListOf<Any?>()
    private var timesUnavailable = 0

    /** Through a real activity, so an Android or a Jetpack that throws something else here fails this. */
    @Test
    fun noPickerOfTheAppsEndsItWhereNoAppHasIt() {
        phone.checkActivities(true)
        val photos = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        val pickers = mapOf<String, (() -> Unit) -> Unit>(
            "a file" to picker(ActivityResultContracts.OpenDocument(), arrayOf("*/*")),
            "files" to picker(ActivityResultContracts.OpenMultipleDocuments(), arrayOf("*/*")),
            "a place to save" to picker(ActivityResultContracts.CreateDocument("application/zip"), "library.zip"),
            "a photo" to picker(ActivityResultContracts.PickVisualMedia(), photos),
            "photos" to picker(ActivityResultContracts.PickMultipleVisualMedia(2), photos)
        )

        for ((picks, launch) in pickers) {
            timesUnavailable = 0
            launch { timesUnavailable++ }
            assertWithMessage("told of the picker for %s", picks).that(timesUnavailable).isEqualTo(1)
        }

        assertThat(shadowOf(activity).nextStartedActivityForResult).isNull()
        assertThat(answers).isEmpty()
    }

    @Test
    fun aPickerAndroidRefusesToOpenIsUnavailableToo() {
        launcherOver(SecurityException("Permission Denial: starting Intent")).launchPicker(FILES) { timesUnavailable++ }

        assertThat(timesUnavailable).isEqualTo(1)
    }

    @Test
    fun aFaultOfTheAppsOwnIsNotHidden() {
        val launcher = launcherOver(IllegalStateException("a fault"))

        assertThrows(IllegalStateException::class.java) { launcher.launchPicker(FILES) { timesUnavailable++ } }
        assertThat(timesUnavailable).isEqualTo(0)
    }

    @Test
    fun theSameLauncherPicksOnceThePhoneHasThePickerAgain() {
        val pick = picker(ActivityResultContracts.OpenDocument(), FILES)
        phone.checkActivities(true)
        pick { timesUnavailable++ }

        phone.checkActivities(false)
        pick { timesUnavailable++ }

        val asked = checkNotNull(shadowOf(activity).nextStartedActivityForResult).intent
        assertThat(asked.action).isEqualTo(Intent.ACTION_OPEN_DOCUMENT)
        val file = Uri.parse("content://files/ridge.gpx")
        shadowOf(activity).receiveResult(asked, Activity.RESULT_OK, Intent().setData(file))
        assertThat(answers).containsExactly(file)
        assertThat(timesUnavailable).isEqualTo(1)
    }

    private fun <I, O> picker(contract: ActivityResultContract<I, O>, input: I): (() -> Unit) -> Unit {
        val launcher = activity.activityResultRegistry.register(contract.toString(), contract) { answers += it }
        return { onUnavailable -> launcher.launchPicker(input, onUnavailable) }
    }

    private fun launcherOver(failure: RuntimeException): ActivityResultLauncher<Array<String>> {
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?
            ): Unit = throw failure
        }
        return registry.register("picker", ActivityResultContracts.OpenDocument()) { answers += it }
    }

    private companion object {
        val FILES = arrayOf("*/*")
    }
}
