package app.openhikes.shell

import android.Manifest
import android.app.Application
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** What My Location makes of Android's answer to its question. */
@RunWith(RobolectricTestRunner::class)
class MyLocationPermissionHostTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val question = QuestionRegistry()
    private val results = mutableListOf<Boolean>()

    @Before
    fun setUp() {
        shadowOf(app).denyPermissions(*LOCATION)
        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides question) {
                MyLocationPermissionHost(
                    permissionRequestToken = 1L,
                    showDeniedNotice = false,
                    callbacks = MyLocationPermissionCallbacks(onResult = { results += it })
                )
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun aQuestionAndroidWithdrewIsNoRefusal() {
        question.answer(emptyMap())

        assertThat(results).isEmpty()
    }

    @Test
    fun anEmptyAnswerWithLocationAllowedFollowsTheHiker() {
        shadowOf(app).grantPermissions(*LOCATION)
        question.answer(emptyMap())

        assertThat(results).containsExactly(true)
    }

    @Test
    fun approximateLocationIsEnough() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        question.answer(LOCATION.associateWith { it == Manifest.permission.ACCESS_COARSE_LOCATION })

        assertThat(results).containsExactly(true)
    }

    @Test
    fun aRefusalIsPassedOn() {
        question.answer(LOCATION.associateWith { false })

        assertThat(results).containsExactly(false)
    }

    private inner class QuestionRegistry :
        ActivityResultRegistry(),
        ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry = this
        private var requestCode = 0

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?
        ) {
            this.requestCode = requestCode
        }

        fun answer(grants: Map<String, Boolean>) = composeRule.runOnUiThread { dispatchResult(requestCode, grants) }
    }

    private companion object {
        val LOCATION = arrayOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
    }
}
