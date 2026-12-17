package app.openhikes.core.network

import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.SharedHikeLinkId
import app.openhikes.core.model.SharedHikeLinkSource
import app.openhikes.core.model.SharedHikeLoad
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The [SharedHikeLinkSource] the app uses: [HttpSharedHikeLinkSource], except that a UI test never
 * reaches the site. Under one, a link answers as if the site could not be asked. A JVM test that
 * wants an answer replaces this binding ([SharedHikeLinkSourceModule]) with a seeded fake instead.
 */
@Singleton
internal class LaunchAwareSharedHikeLinkSource @Inject constructor(
    private val http: HttpSharedHikeLinkSource,
    private val launchConfigHolder: LaunchConfigHolder
) : SharedHikeLinkSource {
    override suspend fun load(id: SharedHikeLinkId): SharedHikeLoad =
        if (launchConfigHolder.current.value.isUiTesting) {
            SharedHikeLoad.Unavailable
        } else {
            http.load(id)
        }
}
