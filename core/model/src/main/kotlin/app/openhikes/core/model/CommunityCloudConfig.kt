package app.openhikes.core.model

/**
 * What a build needs to read the hikes other hikers published: the iOS app's CloudKit container,
 * which of its environments to read, a read-only CloudKit Web Services API token, and the address
 * a report about a published hike is mailed to.
 *
 * Both the token and the address come from the build (see `app/build.gradle.kts`), never from
 * the repository. A build without either never asks the public database anything and lists the
 * curated trails alone: published hikes are shown only by a build that can also take a report
 * about them.
 */
data class CommunityCloudConfig(
    val apiToken: String? = null,
    val reportAddress: String? = null,
    val environment: String = PRODUCTION,
    val containerId: String = CONTAINER_ID
) {
    val isConfigured: Boolean
        get() = !apiToken.isNullOrBlank() &&
            !reportAddress.isNullOrBlank() &&
            environment in ENVIRONMENTS &&
            containerId.isNotBlank()

    // Never the token itself, so a log line or a failed assertion cannot print it.
    override fun toString(): String = "CommunityCloudConfig(containerId=$containerId, environment=$environment, " +
        "hasToken=${!apiToken.isNullOrBlank()}, hasReportAddress=${!reportAddress.isNullOrBlank()})"

    companion object {
        /** The iOS app's container, whose public database holds what hikers published. */
        const val CONTAINER_ID = "iCloud.tappium.com.OpenHikes"
        const val PRODUCTION = "production"
        const val DEVELOPMENT = "development"
        private val ENVIRONMENTS = setOf(PRODUCTION, DEVELOPMENT)

        /** A build that reads nothing published. */
        val NONE = CommunityCloudConfig()
    }
}
