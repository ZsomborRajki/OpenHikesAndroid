package app.openhikes.core.testing.android

import app.openhikes.core.data.FirstRunTipsRepository
import app.openhikes.core.model.CreationTipsAudience
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.FirstRunTipsState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Deterministic in-memory fake for [FirstRunTipsRepository] used across ViewModel and UI tests.
 *
 * Defaults to disabled (`isEnabled = false`) so existing unit tests see zero tips unless a test
 * explicitly enables tips.
 */
class FakeFirstRunTipsRepository(
    initialEnabled: Boolean = false,
    initialRetiredTips: Set<FirstRunTip> = emptySet(),
    initialAudience: CreationTipsAudience = CreationTipsAudience()
) : FirstRunTipsRepository {
    private val stateFlow = MutableStateFlow(
        FirstRunTipsState(
            isEnabled = initialEnabled,
            retiredTips = initialRetiredTips,
            audience = initialAudience
        )
    )

    override val state: StateFlow<FirstRunTipsState> = stateFlow.asStateFlow()

    val usedTips: MutableList<FirstRunTip> = mutableListOf()
    val dismissedTips: MutableList<FirstRunTip> = mutableListOf()
    val creationPillTips: MutableList<FirstRunTip> = mutableListOf()

    override fun onLibraryObserved(holdsAHike: Boolean) {
        stateFlow.update { current ->
            if (!current.isEnabled) return@update current
            val outcome = current.audience.onLibraryLoaded(holdsAHike)
            val nextRetired = if (outcome.retiresCreationTips) {
                current.retiredTips + CreationTipsAudience.CreationTips
            } else {
                current.retiredTips
            }
            current.copy(retiredTips = nextRetired, audience = outcome.audience)
        }
    }

    override fun onCreationPillUsed(tip: FirstRunTip) {
        creationPillTips.add(tip)
        stateFlow.update { current ->
            if (!current.isEnabled) return@update current
            val outcome = current.audience.onCreationPillUsed()
            current.copy(
                retiredTips = current.retiredTips + tip,
                audience = outcome.audience
            )
        }
    }

    override fun markUsed(tip: FirstRunTip) {
        usedTips.add(tip)
        stateFlow.update { current ->
            if (!current.isEnabled) return@update current
            current.copy(retiredTips = current.retiredTips + tip)
        }
    }

    override fun dismiss(tip: FirstRunTip) {
        dismissedTips.add(tip)
        stateFlow.update { current ->
            if (!current.isEnabled) return@update current
            current.copy(retiredTips = current.retiredTips + tip)
        }
    }

    fun setState(next: FirstRunTipsState) {
        stateFlow.value = next
    }
}
