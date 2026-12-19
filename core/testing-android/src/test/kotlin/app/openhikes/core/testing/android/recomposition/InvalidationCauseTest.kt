package app.openhikes.core.testing.android.recomposition

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class InvalidationCauseTest {
    private data class WalkState(val meters: Int) {
        data class Paused(val seconds: Int)
    }

    @Test
    fun aStateIsNamedByTheTypeItHoldsWithTheTypesAroundIt() {
        assertThat(describeInvalidation(mutableStateOf(WalkState(meters = 5))))
            .isEqualTo("State<InvalidationCauseTest.WalkState>")
        assertThat(describeInvalidation(mutableStateOf(WalkState.Paused(seconds = 5))))
            .isEqualTo("State<InvalidationCauseTest.WalkState.Paused>")
        assertThat(describeInvalidation(mutableIntStateOf(3))).isEqualTo("State<Int>")
        assertThat(describeInvalidation(mutableStateOf<WalkState?>(null))).isEqualTo("State<null>")
    }

    @Test
    fun aDerivedStateSaysSo() {
        val meters = mutableIntStateOf(3)

        assertThat(describeInvalidation(derivedStateOf { meters.intValue > 2 })).isEqualTo("derivedStateOf<Boolean>")
    }

    @Test
    fun aCollectionOrALambdaHasTheSameNameWhateverImplementsIt() {
        val onClick: () -> Unit = { }

        assertThat(describeInvalidation(mutableStateOf(emptyList<Int>()))).isEqualTo("State<List>")
        assertThat(describeInvalidation(mutableStateOf(listOf(1, 2, 3)))).isEqualTo("State<List>")
        assertThat(describeInvalidation(mutableStateOf(mapOf(1 to 2)))).isEqualTo("State<Map>")
        assertThat(describeInvalidation(mutableStateOf(onClick))).isEqualTo("State<lambda>")
    }

    @Test
    fun aScopeInvalidatedByHandAndAnObjectThatIsNotAStateAreNamedPlainly() {
        assertThat(describeInvalidation(null)).isEqualTo("invalidate()")
        assertThat(describeInvalidation(mutableStateListOf(1))).isEqualTo("SnapshotStateList")
    }
}
