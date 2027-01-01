package app.openhikes.core.network

import app.openhikes.core.model.AppBuildInfo
import app.openhikes.core.model.LegalLinks

/**
 * Formats the `User-Agent` header every request of the app carries: map data, forecasts and weather
 * warnings, Overpass, Wikimedia, and shared hike links. Some of these services ask an app to name
 * itself.
 */
object OpenHikesUserAgent {
    const val HEADER_NAME = "User-Agent"

    fun build(buildInfo: AppBuildInfo): String {
        val version = buildInfo.versionName.ifBlank { DEFAULT_VERSION }
        return "OpenHikes/$version (Android; +${LegalLinks.GITHUB_REPOSITORY_URL})"
    }

    private const val DEFAULT_VERSION = "0.1.0"
}
