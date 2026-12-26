package app.openhikes.core.wearable

import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Build the real request without constructing a Play client or contacting an account. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PlayDriveAuthorizationTest {
    @Test
    fun firstTapRequestsAccountChoiceAndOnlyThePrivateAppFolder() {
        val request = driveAuthorizationRequest(null)
        assertThat(request.prompt).isEqualTo(AuthorizationRequest.Prompt.SELECT_ACCOUNT)
        assertThat(request.account).isNull()
        assertPrivateScope(request)
    }

    @Test
    fun laterRequestsPinTheChosenAccountWithoutForcingAConsentScreen() {
        val request = driveAuthorizationRequest("hiker@example.org")
        assertThat(request.account?.name).isEqualTo("hiker@example.org")
        assertThat(request.account?.type).isEqualTo("com.google")
        assertThat(request.prompt).isEqualTo(AuthorizationRequest.Prompt.NOT_SET)
        assertPrivateScope(request)
    }

    private fun assertPrivateScope(request: AuthorizationRequest) {
        assertThat(request.requestedScopes.map { it.scopeUri })
            .containsExactly("https://www.googleapis.com/auth/drive.appdata")
        assertThat(request.optOutIncludingGrantedScopes).isTrue()
        assertThat(request.isOfflineAccessRequested).isFalse()
        assertThat(request.serverClientId).isNull()
    }
}
