package app.openhikes.core.common.sync

import java.io.IOException

/** Only the Backup screen may launch a consent prompt. Automatic sync leaves one unanswered. */
interface DriveAuthorization<Prompt, Reply> {
    /** A null email asks the hiker to pick an account. Otherwise request exactly that account. */
    suspend fun request(email: String?): DriveGrant<Prompt>

    fun answer(reply: Reply): DriveGrant.Access

    suspend fun invalidate(token: String)
}

sealed interface DriveGrant<out Prompt> {
    /** Short-lived. Never put this in UI state, a log, saved state or the preferences. */
    class Access(val token: String) : DriveGrant<Nothing>
    class Consent<Prompt>(val prompt: Prompt) : DriveGrant<Prompt>
}

class DriveUnavailableException : IOException()
class DriveConfigurationException : IOException()
class DriveAccessDeniedException : IOException()
