package app.openhikes.core.map

import android.content.Context
import androidx.startup.Initializer

/**
 * Turns off the memory limit that JavaCPP, the layer MapLibre Native reaches Kotlin through, sets
 * for the whole process, before any map code can load it.
 *
 * JavaCPP compares a reading of the whole process, not of its own memory, with four times the Java
 * heap limit. The reading is the process's memory in RAM without shared pages, such as files mapped
 * into memory, so it is less than the app's whole memory. Above the limit, every new native pointer
 * holds a lock shared by all threads while it forces up to ten garbage collections, 100 ms apart,
 * and then throws `OutOfMemoryError`. MapLibre makes such pointers in callbacks on its own threads,
 * where the pending error aborts the app.
 *
 * On CI's tablet emulator (a 192 MB heap, so a limit of 768 MB) this ended the app when JavaCPP read
 * 809 MB and 867 MB, after one pointer's ten collections had held the lock for 16 and 21 seconds.
 * Read correctly, they were about a quarter of that. JavaCPP multiplies the kernel's page count by
 * the page size the process is told, and that emulator tells it 16 KB while its kernel counts 4 KB
 * pages. On a tablet emulator that counts correctly the same reading was at most 237 MB in the same
 * test, and 323 MB while the map was panned and zoomed quickly.
 *
 * The limit is turned off rather than raised because it can misread the memory, and knows neither
 * how much the phone has free nor what Android allows the app. Most of what it counts is not on the
 * Java heap, so collecting garbage hardly helps, and any higher number would freeze and abort the
 * app in the same way once reached. What still applies without it:
 * - Android's own limits. The Java heap keeps its limit. When the phone runs short, Android
 *   compresses memory and ends processes in the background first, and from Android 17 it can also
 *   slow down, and then end, an app above the limit it sets by the phone's memory.
 * - JavaCPP's `maxBytes`, its limit on the native memory it allocated itself, by default the size of
 *   the Java heap. That memory is freed when its pointers are collected, so collecting helps there.
 *
 * JavaCPP reads the setting once, when its `Pointer` class loads, so it has to be there first.
 * Android creates a process's content providers before `Application.onCreate`, and so before any
 * activity, service, receiver, widget, or worker in it, and App Startup runs this from its
 * provider. The app has a single process, and none of its other providers touches JavaCPP. Being
 * in this module's manifest, it also covers instrumented tests, which start another `Application`.
 *
 * MapLibre Compose 0.21.0 and later no longer use JavaCPP, so moving there retires this class.
 */
internal class MapMemoryGuardInitializer : Initializer<Unit> {
    override fun create(context: Context) {
        System.setProperty(JAVACPP_PROCESS_MEMORY_LIMIT, NO_LIMIT)
    }

    override fun dependencies(): List<Class<out Initializer<*>>> = emptyList()
}

private const val JAVACPP_PROCESS_MEMORY_LIMIT = "org.bytedeco.javacpp.maxPhysicalBytes"
private const val NO_LIMIT = "0"
