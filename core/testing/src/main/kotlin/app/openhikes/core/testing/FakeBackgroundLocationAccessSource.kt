package app.openhikes.core.testing

import app.openhikes.core.model.BackgroundLocationAccess
import app.openhikes.core.model.BackgroundLocationAccessSource

/**
 * [BackgroundLocationAccessSource] answering whatever [access] is set to, so a test can grant,
 * decline, lower, or withdraw location the way the hiker does in Android's settings.
 */
class FakeBackgroundLocationAccessSource(
    @Volatile var access: BackgroundLocationAccess = BackgroundLocationAccess.ALL_THE_TIME
) : BackgroundLocationAccessSource {
    override fun current(): BackgroundLocationAccess = access
}
