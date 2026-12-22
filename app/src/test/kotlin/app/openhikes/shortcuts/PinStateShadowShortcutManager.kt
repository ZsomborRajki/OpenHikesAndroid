package app.openhikes.shortcuts

import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowShortcutManager
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/**
 * A shortcut manager whose pinned shortcuts read as disabled once they are, and stay pinned once
 * they are updated, as Android's do and Robolectric's do not. It notes each call that changes a pin.
 */
@Implements(ShortcutManager::class)
class PinStateShadowShortcutManager : ShadowShortcutManager() {
    /** Each disable with its reason. */
    val disabled = mutableListOf<Pair<List<String>, String>>()

    /** The ids of each enable. */
    val enabled = mutableListOf<List<String>>()

    /** The ids of each update, which Android limits for an app in the background. */
    val updated = mutableListOf<List<String>>()

    /** Makes [updateShortcuts] refuse, as Android does past its limit for an app in the background. */
    var refusesUpdates = false

    /** Pins the hiker took off the home screen: Android no longer lists them as pinned. */
    val takenOffHomeScreen = mutableSetOf<String>()

    @Implementation
    override fun getShortcuts(matchFlags: Int): List<ShortcutInfo> =
        if (matchFlags == ShortcutManager.FLAG_MATCH_PINNED) {
            // Robolectric's own answer leaves out a pin once it was updated; Android's does not.
            pinnedShortcuts.filterNot { it.id in takenOffHomeScreen }
        } else {
            super.getShortcuts(matchFlags)
        }

    @Implementation
    override fun disableShortcuts(shortcutIds: List<String>, disabledMessage: CharSequence) {
        disabled += shortcutIds to disabledMessage.toString()
        flagPinned(shortcutIds, "addFlags")
        super.disableShortcuts(shortcutIds, disabledMessage)
    }

    @Implementation
    override fun enableShortcuts(shortcutIds: List<String>) {
        enabled += shortcutIds
        flagPinned(shortcutIds, "clearFlags")
        super.enableShortcuts(shortcutIds)
    }

    @Implementation
    override fun updateShortcuts(shortcutInfoList: List<ShortcutInfo>): Boolean {
        if (refusesUpdates) return false
        updated += shortcutInfoList.map { it.id }
        return super.updateShortcuts(shortcutInfoList)
    }

    private fun flagPinned(shortcutIds: List<String>, method: String) {
        for (pinned in pinnedShortcuts.filter { it.id in shortcutIds }) {
            ReflectionHelpers.callInstanceMethod<Unit>(
                pinned,
                method,
                ClassParameter.from(Int::class.javaPrimitiveType, FLAG_DISABLED)
            )
        }
    }

    private companion object {
        /** `ShortcutInfo.FLAG_DISABLED`, which the SDK hides. */
        const val FLAG_DISABLED = 1 shl 6
    }
}
