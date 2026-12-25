package app.openhikes.feature.places

import android.os.Bundle
import android.os.Parcel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.SAVED_STATE_REGISTRY_OWNER_KEY
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.VIEW_MODEL_STORE_OWNER_KEY
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.enableSavedStateHandles
import androidx.lifecycle.viewmodel.MutableCreationExtras
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner

/**
 * What Android keeps of one screen when it ends the app's process: nothing but the bytes [save] took
 * as the screen stopped. [restart] is the next process, whose view model gets a [handle] made of them.
 */
internal class ScreenSavedState {
    private var saved: ByteArray? = null
    private var process = Process(restored = null)

    val handle: SavedStateHandle
        get() = process.handle

    /** Saves the state as it is now, and answers how many bytes Android has to carry for it. */
    fun save(): Int {
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(process.save())
            return parcel.marshall().also { saved = it }.size
        } finally {
            parcel.recycle()
        }
    }

    fun restart() {
        val bytes = checkNotNull(saved) { "Android saves the state before it ends the process" }
        val parcel = Parcel.obtain()
        try {
            parcel.unmarshall(bytes, 0, bytes.size)
            parcel.setDataPosition(0)
            process = Process(restored = parcel.readBundle(javaClass.classLoader))
        } finally {
            parcel.recycle()
        }
    }

    private class Process(restored: Bundle?) :
        SavedStateRegistryOwner,
        ViewModelStoreOwner {
        private val lifecycleRegistry = LifecycleRegistry.createUnsafe(this)
        private val controller = SavedStateRegistryController.create(this)

        override val lifecycle: Lifecycle get() = lifecycleRegistry
        override val savedStateRegistry get() = controller.savedStateRegistry
        override val viewModelStore = ViewModelStore()

        val handle: SavedStateHandle

        init {
            enableSavedStateHandles()
            controller.performRestore(restored)
            lifecycleRegistry.currentState = Lifecycle.State.RESUMED
            val extras = MutableCreationExtras()
            extras[SAVED_STATE_REGISTRY_OWNER_KEY] = this
            extras[VIEW_MODEL_STORE_OWNER_KEY] = this
            extras[ViewModelProvider.VIEW_MODEL_KEY] = "screen"
            handle = extras.createSavedStateHandle()
        }

        fun save() = Bundle().also(controller::performSave)
    }
}
