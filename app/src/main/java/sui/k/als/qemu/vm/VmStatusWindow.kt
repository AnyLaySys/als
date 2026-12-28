package sui.k.als.qemu.vm

import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.MaterialTheme
import sui.k.als.ui.ALSTheme
import sui.k.als.ui.runningColor
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.*
import androidx.savedstate.*
import kotlinx.coroutines.*
import sui.k.als.Log

internal fun canShowVmStatus(context: Context) =
    Build.MANUFACTURER.lowercase() in setOf("oppo", "oneplus", "realme") &&
        Settings.canDrawOverlays(context)

// Only MainActivity instances that have started and have not stopped count.
// A transition between two ALS screens must not flash a floating window.
internal var visibleActivities by mutableIntStateOf(0)

internal class VmStatusWindow(private val app: Context) {
    private var active: Window? = null

    suspend fun monitor() {
        try {
            snapshotFlow {
                if (visibleActivities > 0) 0
                else VMRuntime.workers.count { it.state == VMRunState.Running }
            }.collect { count ->
                if (count == 0) {
                    active?.close()
                    active = null
                } else if (active == null && canShowVmStatus(app)) {
                    runCatching {
                        val screen = app.getSystemService(DisplayManager::class.java)
                            .getDisplay(Display.DEFAULT_DISPLAY) ?: return@runCatching
                        val ctx = app.createWindowContext(screen, LayoutParams.TYPE_APPLICATION_OVERLAY, null)
                        val window = Window(ctx)
                        active = window
                        window.show()
                    }.onFailure {
                        active?.close()
                        active = null
                        Log.error("VM", "Status window unavailable", it)
                    }
                }
            }
        } finally {
            active?.close()
            active = null
        }
    }

    private class Window(val context: Context) : SavedStateRegistryOwner {
        override val lifecycle = LifecycleRegistry(this)
        private val controller = SavedStateRegistryController.create(this)
        override val savedStateRegistry get() = controller.savedStateRegistry
        private val manager = context.getSystemService(WindowManager::class.java)
        private val view = ComposeView(context)

        fun show() {
            controller.performRestore(null)
            lifecycle.currentState = Lifecycle.State.RESUMED
            view.setViewTreeLifecycleOwner(this)
            view.setViewTreeSavedStateRegistryOwner(this)
            view.setContent {
                ALSTheme {
                    val scheme = MaterialTheme.colorScheme
                    val shape = RoundedCornerShape(12.dp)
                    val count = VMRuntime.workers.count { it.state == VMRunState.Running }
                    Row(
                        Modifier.background(scheme.surfaceContainerLow, shape)
                            .border(1.dp, scheme.outlineVariant, shape)
                            .clickable {
                                context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
                                    context.startActivity(it)
                                }
                            }.heightIn(min = 48.dp).padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.size(8.dp).background(scheme.runningColor, CircleShape))
                        Spacer(Modifier.width(8.dp))
                        BasicText("ALS $count", style = TextStyle(
                            color = scheme.onSurface, fontFamily = FontFamily.Monospace, fontSize = 14.sp))
                    }
                }
            }
            manager.addView(view, LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                LayoutParams.TYPE_APPLICATION_OVERLAY, LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                title = "ALS VM"
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
            })
        }

        fun close() {
            runCatching { if (view.isAttachedToWindow) manager.removeViewImmediate(view) }
            view.disposeComposition()
            if (lifecycle.currentState != Lifecycle.State.INITIALIZED)
                lifecycle.currentState = Lifecycle.State.DESTROYED
        }
    }
}
