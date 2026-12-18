package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CommunityCloudConfigTest {
    @Test
    fun aBuildReadsPublishedHikesOnlyWithATokenAndAReportAddress() {
        assertThat(CommunityCloudConfig.NONE.isConfigured).isFalse()
        assertThat(CommunityCloudConfig(apiToken = "token").isConfigured).isFalse()
        assertThat(CommunityCloudConfig(reportAddress = "reports@example.org").isConfigured).isFalse()
        assertThat(CommunityCloudConfig(apiToken = " ", reportAddress = "reports@example.org").isConfigured).isFalse()
        assertThat(
            CommunityCloudConfig(apiToken = "token", reportAddress = "reports@example.org").isConfigured
        ).isTrue()
    }

    @Test
    fun onlyTheContainersTwoEnvironmentsAreRead() {
        val base = CommunityCloudConfig(apiToken = "token", reportAddress = "reports@example.org")

        assertThat(base.environment).isEqualTo(CommunityCloudConfig.PRODUCTION)
        assertThat(base.containerId).isEqualTo("iCloud.tappium.com.OpenHikes")
        assertThat(base.copy(environment = CommunityCloudConfig.DEVELOPMENT).isConfigured).isTrue()
        assertThat(base.copy(environment = "staging").isConfigured).isFalse()
    }

    @Test
    fun neverPrintsTheToken() {
        val config = CommunityCloudConfig(apiToken = "secret-token-value", reportAddress = "reports@example.org")

        assertThat(config.toString()).doesNotContain("secret-token-value")
        assertThat(config.toString()).contains("hasToken=true")
    }
}
