package rip.failed.hydrangea

import android.content.Context
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * A WindowManager-attached view tree has no Activity, so Compose finds no
 * ViewTreeLifecycleOwner and throws on first composition. Implementing the interface is
 * not enough — the view-tree tags must be seeded, which is what findViewTree*Owner reads.
 */
class OverlayHost(context: Context) : FrameLayout(context), LifecycleOwner, SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle get() = lifecycleRegistry

    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    init {
        savedStateController.performRestore(null)
        setViewTreeLifecycleOwner(this)
        setViewTreeSavedStateRegistryOwner(this)
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
    }

    /** Set by the composition so the service can drive the drawer from outside Compose. */
    @Volatile
    private var openDrawerCallback: (() -> Unit)? = null

    fun bindOpenDrawer(cb: (() -> Unit)?) {
        openDrawerCallback = cb
    }

    fun openDrawer() {
        post { openDrawerCallback?.invoke() }
    }

    fun destroy() {
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
    }
}
