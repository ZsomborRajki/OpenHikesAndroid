package app.openhikes.core.testing

import app.openhikes.core.model.BackgroundAllowances
import app.openhikes.core.model.BackgroundAllowancesSource

/**
 * [BackgroundAllowancesSource] answering whatever [allowances] is set to, so a test can turn
 * notifications off or restrict battery use the way the hiker does in Android's settings.
 */
class FakeBackgroundAllowancesSource(
    @Volatile var allowances: BackgroundAllowances = BackgroundAllowances.ALL
) : BackgroundAllowancesSource {
    override fun current(): BackgroundAllowances = allowances
}
