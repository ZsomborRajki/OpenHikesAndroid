package app.openhikes.wear.record

import app.openhikes.core.model.DistanceUnit
import kotlinx.coroutines.flow.MutableStateFlow

/** The unit a test says the phone shows figures in; `null` for one this process has not read yet. */
class FakeWatchDistanceUnitSource(unit: DistanceUnit? = DistanceUnit.METRIC) : WatchDistanceUnitSource {
    override val unit = MutableStateFlow(unit)
}
