package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TipLaunchTest {
    @Test
    fun productionLaunchUsesLiveStore() {
        assertThat(
            TipLaunch.resolve(isUiTesting = false, showsTips = false, storeFailed = false)
        ).isEqualTo(TipLaunch.LIVE)
    }

    @Test
    fun uiTestLaunchIsOffByDefaultAndFreshWhenOptedIn() {
        assertThat(
            TipLaunch.resolve(isUiTesting = true, showsTips = false, storeFailed = false)
        ).isEqualTo(TipLaunch.OFF)
        assertThat(
            TipLaunch.resolve(isUiTesting = true, showsTips = true, storeFailed = false)
        ).isEqualTo(TipLaunch.FRESH)
    }

    @Test
    fun failedStoreAlwaysDisablesTips() {
        assertThat(
            TipLaunch.resolve(isUiTesting = false, showsTips = false, storeFailed = true)
        ).isEqualTo(TipLaunch.OFF)
        assertThat(
            TipLaunch.resolve(isUiTesting = true, showsTips = true, storeFailed = true)
        ).isEqualTo(TipLaunch.OFF)
    }
}
