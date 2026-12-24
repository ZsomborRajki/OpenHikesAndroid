package app.openhikes.wear.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.wear.record.WatchStorage
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Whether the home screen has a full watch to name. */
@HiltViewModel
class WatchStorageViewModel @Inject constructor(private val storage: WatchStorage) : ViewModel() {
    private val full = MutableStateFlow(false)

    /** Whether the watch had no storage left when the home screen last came on screen. */
    val isFull: StateFlow<Boolean> = full.asStateFlow()

    /** The home screen came on screen: the hiker may have freed some space meanwhile. */
    fun onShown() {
        viewModelScope.launch { full.value = storage.isFull() }
    }
}
