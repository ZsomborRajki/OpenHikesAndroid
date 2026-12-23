package app.openhikes.wear.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.model.DistanceUnit
import app.openhikes.wear.record.WatchDistanceUnitSource
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** The one unit every screen of the watch app shows its figures in ([WatchDistanceUnitSource]). */
@HiltViewModel
class DistanceUnitViewModel @Inject constructor(units: WatchDistanceUnitSource) : ViewModel() {
    val distanceUnit: StateFlow<DistanceUnit> = units.unit.map { units.current() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), units.current())
}
