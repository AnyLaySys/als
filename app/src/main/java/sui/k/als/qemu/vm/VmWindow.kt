package sui.k.als.qemu.vm

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.os.Build
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.util.Consumer
import org.json.JSONObject
import sui.k.als.Log
import kotlin.math.roundToInt

internal fun autoVmWindow(
    manufacturer: String, running: Boolean, kbase: Boolean, supported: Boolean, controlsOpen: Boolean
): Boolean = running && kbase && supported && !controlsOpen &&
    manufacturer.lowercase() in setOf("oppo", "oneplus", "realme")

internal fun vmWindowRatio(width: Int, height: Int): Int =
    (1000.0 * width / height.coerceAtLeast(1)).roundToInt().coerceIn(420, 2380)

@Composable
internal fun rememberVmPip(activity: Activity?): Boolean {
    var pip by remember(activity) { mutableStateOf(activity?.isInPictureInPictureMode == true) }
    DisposableEffect(activity) {
        val owner = activity as? ComponentActivity
        val listener = Consumer<PictureInPictureModeChangedInfo> { pip = it.isInPictureInPictureMode }
        owner?.addOnPictureInPictureModeChangedListener(listener)
        onDispose { owner?.removeOnPictureInPictureModeChangedListener(listener) }
    }
    return pip
}

@Composable
internal fun VmWindowPolicy(
    activity: Activity, launch: VMLaunch, width: Int, height: Int, controlsOpen: Boolean
) {
    val supported = remember(activity) {
        activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }
    val kbase = remember(launch) {
        launch.backend == VMBackend.Gzvm &&
            JSONObject(launch.configuration).optString("displayDevice") == "virtio-gpu-kbase-pci"
    }
    val enabled = autoVmWindow(Build.MANUFACTURER, VMRuntime.state == VMRunState.Running,
        kbase, supported, controlsOpen)
    DisposableEffect(activity, enabled, width, height) {
        val owner = activity as? ComponentActivity
        val onLeave = Runnable {
            if (canShowVmStatus(activity) || activity.isDestroyed || activity.isFinishing || activity.isInPictureInPictureMode ||
                VMRuntime.state != VMRunState.Running) return@Runnable
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(vmWindowRatio(width, height), 1000))
                .build()
            runCatching {
                if (!activity.enterPictureInPictureMode(params))
                    Log.info("Display", "Picture-in-picture unavailable")
            }.onFailure { Log.error("Display", "Cannot enter picture-in-picture", it) }
        }
        if (enabled) owner?.addOnUserLeaveHintListener(onLeave)
        onDispose { if (enabled) owner?.removeOnUserLeaveHintListener(onLeave) }
    }
}
