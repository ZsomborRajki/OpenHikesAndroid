package app.openhikes.core.testing.android

import android.app.PendingIntent
import android.content.Intent
import app.openhikes.core.data.DriveSync
import app.openhikes.core.model.DriveSyncState
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow

@Singleton
class FakeDriveSync @Inject constructor() : DriveSync {
    override val state = MutableStateFlow(DriveSyncState())
    override val consent = MutableStateFlow<PendingIntent?>(null)
    val replies = mutableListOf<Intent?>()
    var launches = 0
    var departures = 0
    var connects = 0
    var disconnects = 0

    override fun onAppForegrounded() {
        launches++
    }

    override fun onAppBackgrounded() {
        departures++
    }

    override fun connect() {
        connects++
    }

    override fun takeConsent(request: PendingIntent): Boolean = consent.compareAndSet(request, null)

    override fun answerConsent(reply: Intent?) {
        replies.add(reply)
    }

    override fun disconnect() {
        disconnects++
    }
}
