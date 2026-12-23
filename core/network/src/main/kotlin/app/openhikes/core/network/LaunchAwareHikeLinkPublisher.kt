package app.openhikes.core.network

import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.HikeLinkAnswer
import app.openhikes.core.model.HikeLinkKey
import app.openhikes.core.model.HikeLinkPublisher
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The [HikeLinkPublisher] the app uses: [HttpHikeLinkPublisher], except that a UI test never
 * reaches the site, which strangers read. Under one, the site answers as if it could not be asked.
 */
@Singleton
internal class LaunchAwareHikeLinkPublisher @Inject constructor(
    private val http: HttpHikeLinkPublisher,
    private val launchConfigHolder: LaunchConfigHolder
) : HikeLinkPublisher {
    override suspend fun publish(key: HikeLinkKey, document: ByteArray): HikeLinkAnswer =
        if (isUiTesting()) HikeLinkAnswer.UNAVAILABLE else http.publish(key, document)

    override suspend fun stop(key: HikeLinkKey): HikeLinkAnswer =
        if (isUiTesting()) HikeLinkAnswer.UNAVAILABLE else http.stop(key)

    private fun isUiTesting(): Boolean = launchConfigHolder.current.value.isUiTesting
}
