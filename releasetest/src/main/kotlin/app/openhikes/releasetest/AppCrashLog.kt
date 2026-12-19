package app.openhikes.releasetest

import androidx.test.uiautomator.UiDevice

/**
 * The device's crash log, read for one app: every Java crash of its processes and every native
 * crash naming it. A crash can end a background worker, or be followed by a restart that the next
 * screen hides, so a journey reads this as well as the screen.
 */
class AppCrashLog(private val device: UiDevice, private val packageName: String) {
    fun clear() {
        device.executeShellCommand("logcat -b crash -c")
    }

    /** The crash log's lines about the app since [clear]. */
    fun lines(): List<String> {
        val log = device.executeShellCommand("logcat -b crash -d").lines()
        val appPids = log.mapNotNull { line ->
            PROCESS_LINE.find(line)?.destructured?.takeIf { (process, _) -> process == packageName }?.component2()
        }.toSet()
        return log.filter { line ->
            ">>> $packageName <<<" in line || LOG_LINE_PID.find(line)?.groupValues?.get(1) in appPids
        }
    }

    /** The crash, ready to append to a failure message, or nothing when the app has not crashed. */
    fun report(): String = lines()
        .takeIf { it.isNotEmpty() }
        ?.joinToString(separator = "\n", prefix = "\nThe app crashed:\n")
        .orEmpty()

    private companion object {
        // "Process: app.openhikes, PID: 1234" opens each Java crash.
        val PROCESS_LINE = Regex("""Process: ([\w.]+), PID: (\d+)""")

        // Logcat's threadtime format: date, time, pid, tid, level, tag.
        val LOG_LINE_PID = Regex("""^\S+\s+\S+\s+(\d+)\s""")
    }
}
