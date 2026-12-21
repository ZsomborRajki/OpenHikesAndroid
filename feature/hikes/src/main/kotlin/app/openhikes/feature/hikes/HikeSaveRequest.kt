package app.openhikes.feature.hikes

import androidx.lifecycle.SavedStateHandle
import app.openhikes.core.model.HikeExportFormat
import app.openhikes.core.model.HikeId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class HikeSaveRequest(
    val id: String,
    val format: HikeExportFormat,
    val fileName: String,
    val waitingForResult: Boolean = false
)

/** Restores just the picker's identity and phase. A different hike cannot claim the result. */
internal class HikeSaveRequests(hikeId: HikeId, private val savedState: SavedStateHandle) {
    private val key = "hikeSaveRequest:${hikeId.value}"
    private val current = MutableStateFlow(
        savedState.get<ArrayList<String>>(key)?.takeIf { it.size == SAVED_FIELD_COUNT }?.let { fields ->
            val formatName = fields[FORMAT_FIELD]
            val format = HikeExportFormat.entries.firstOrNull { it.name == formatName } ?: return@let null
            HikeSaveRequest(
                id = fields[ID_FIELD],
                format = format,
                fileName = fields[FILE_NAME_FIELD],
                waitingForResult = fields[WAITING_FIELD].toBoolean()
            )
        }
    )
    val request = current.asStateFlow()

    fun prepare(request: HikeSaveRequest) = update(request)

    fun claimLaunch(id: String): Boolean {
        val request = current.value?.takeIf { it.id == id && !it.waitingForResult } ?: return false
        update(request.copy(waitingForResult = true))
        return true
    }

    fun consumeResult(id: String): HikeSaveRequest? {
        val request = current.value?.takeIf { it.id == id && it.waitingForResult } ?: return null
        update(null)
        return request
    }

    private fun update(request: HikeSaveRequest?) {
        savedState[key] = request?.let {
            arrayListOf(it.id, it.format.name, it.fileName, it.waitingForResult.toString())
        }
        current.value = request
    }

    private companion object {
        const val ID_FIELD = 0
        const val FORMAT_FIELD = 1
        const val FILE_NAME_FIELD = 2
        const val WAITING_FIELD = 3
        const val SAVED_FIELD_COUNT = 4
    }
}
