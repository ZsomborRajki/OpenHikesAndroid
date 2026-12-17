package app.openhikes.di

import app.openhikes.core.common.ApplicationScope
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A Hilt test that names Hilt's own application, as journeys did before their application scope
 * ended with the test, is refused with the line to write instead.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class TestApplicationScopeModuleTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Inject
    @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    @Test
    fun aHiltTestOnHiltTestApplicationIsToldWhichApplicationToName() {
        val failure = assertThrows(IllegalStateException::class.java) { hiltRule.inject() }

        assertThat(failure).hasMessageThat().contains(HiltTestApplication::class.java.name)
        assertThat(failure).hasMessageThat()
            .contains("@Config(application = JourneyApplication_Application::class)")
    }
}
