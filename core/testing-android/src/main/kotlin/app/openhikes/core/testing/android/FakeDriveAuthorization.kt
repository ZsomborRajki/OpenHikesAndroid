package app.openhikes.core.testing.android

import android.app.PendingIntent
import android.content.Intent
import app.openhikes.core.common.sync.DriveAuthorization
import app.openhikes.core.common.sync.DriveGrant

class FakeDriveAuthorization : DriveAuthorization<PendingIntent, Intent> {
    var requestGrant: suspend () -> DriveGrant<PendingIntent> = { DriveGrant.Access("from-cache") }
    val requests = mutableListOf<String?>()
    val replies = mutableListOf<Intent>()
    val invalidations = mutableListOf<String>()

    override suspend fun request(email: String?): DriveGrant<PendingIntent> {
        requests.add(email)
        return requestGrant()
    }

    override fun answer(reply: Intent): DriveGrant.Access {
        replies.add(reply)
        return DriveGrant.Access("from-picker")
    }

    override suspend fun invalidate(token: String) {
        invalidations.add(token)
    }
}
