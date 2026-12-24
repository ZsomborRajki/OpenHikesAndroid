package app.openhikes.core.testing.android

import app.openhikes.core.location.EndedProcesses
import javax.inject.Inject
import javax.inject.Singleton

/** Whatever ended the app's last process, it was not the hiker, unless a test says so. */
@Singleton
class FakeEndedProcesses @Inject constructor() : EndedProcesses {
    @Volatile
    var hikerStoppedTheApp: Boolean = false

    override fun didHikerStopTheApp(): Boolean = hikerStoppedTheApp
}
