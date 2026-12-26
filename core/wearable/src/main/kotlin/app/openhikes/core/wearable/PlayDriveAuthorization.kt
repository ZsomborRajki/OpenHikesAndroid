package app.openhikes.core.wearable

import android.accounts.Account
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import app.openhikes.core.common.sync.DriveAccessDeniedException
import app.openhikes.core.common.sync.DriveAuthorization
import app.openhikes.core.common.sync.DriveConfigurationException
import app.openhikes.core.common.sync.DriveGrant
import app.openhikes.core.common.sync.DriveUnavailableException
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailabilityLight
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.tasks.await

/**
 * Phone-only bridge at the Play services boundary. OpenHikes needs authorization for its
 * private Drive folder, not an OpenHikes account, an ID token, a client secret or a server.
 * The watch never binds this class or ships the authorization library.
 */
class PlayDriveAuthorization @Inject constructor(@ApplicationContext private val context: Context) :
    DriveAuthorization<PendingIntent, Intent> {
    private val client by lazy { Identity.getAuthorizationClient(context) }

    override suspend fun request(email: String?): DriveGrant<PendingIntent> {
        val availability = GoogleApiAvailabilityLight.getInstance().isGooglePlayServicesAvailable(context)
        if (availability != ConnectionResult.SUCCESS) throw DriveUnavailableException()
        val result = try {
            client.authorize(driveAuthorizationRequest(email)).await()
        } catch (failure: ApiException) {
            throw failure.asDriveFailure()
        }
        return result.pendingIntent?.let { DriveGrant.Consent(it) } ?: result.access()
    }

    override fun answer(reply: Intent): DriveGrant.Access = try {
        client.getAuthorizationResultFromIntent(reply).access()
    } catch (failure: ApiException) {
        throw failure.asDriveFailure()
    }

    private fun ApiException.asDriveFailure(): IOException = when (statusCode) {
        CommonStatusCodes.DEVELOPER_ERROR -> DriveConfigurationException()
        CommonStatusCodes.INVALID_ACCOUNT, CommonStatusCodes.SIGN_IN_REQUIRED -> DriveAccessDeniedException()
        else -> IOException("Google authorization unavailable")
    }

    override suspend fun invalidate(token: String) {
        try {
            client.clearToken(ClearTokenRequest.builder().setToken(token).build()).await()
        } catch (_: ApiException) {
            throw DriveAccessDeniedException()
        }
    }

    private fun AuthorizationResult.access(): DriveGrant.Access {
        val value = accessToken
        if (value.isNullOrBlank() || APP_DATA !in grantedScopes) throw DriveAccessDeniedException()
        return DriveGrant.Access(value)
    }
}

private const val APP_DATA = "https://www.googleapis.com/auth/drive.appdata"

internal fun driveAuthorizationRequest(email: String?): AuthorizationRequest {
    val request = AuthorizationRequest.builder()
        .setRequestedScopes(listOf(Scope(APP_DATA)))
        .setOptOutIncludingGrantedScopes(true)
    if (email == null) {
        request.setPrompt(AuthorizationRequest.Prompt.SELECT_ACCOUNT)
    } else {
        request.setAccount(Account(email, "com.google"))
    }
    return request.build()
}
