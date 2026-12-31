package sui.k.als.qemu.vm

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import sui.k.als.R
import kotlin.coroutines.resume

// Sample the guest surface only. Never feed our own indicator back into the test.
// PixelCopy owns the destination until the callback, even after we leave composition.
private suspend fun SurfaceView.countVisiblePixels(): Int {
    if (!isAttachedToWindow || !holder.surface.isValid) return -1
    return suspendCancellableCoroutine { result ->
        val image = Bitmap.createBitmap(BootDisplay.WIDTH, BootDisplay.HEIGHT, Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(this, image, { status ->
                val visible = if (result.isActive && status == PixelCopy.SUCCESS) {
                    val pixels = IntArray(image.width * image.height)
                    image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
                    pixels.count { (it and 0xffffff) != 0 }
                } else -1
                image.recycle()
                result.resume(visible)
            }, Handler(Looper.getMainLooper()))
        } catch (_: IllegalArgumentException) {
            // The Surface can be detached between isValid and request.
            image.recycle()
            result.resume(-1)
        }
    }
}

@Composable
internal fun BoxScope.BootDisplayHint(boot: BootDisplay, screen: SurfaceView) {
    var visible by remember(boot, screen) { mutableStateOf(false) }
    LaunchedEffect(boot, screen) {
        while (boot.active(SystemClock.elapsedRealtime())) {
            delay(500)
            if (!boot.active(SystemClock.elapsedRealtime())) break
            val count = withTimeoutOrNull(1500) { screen.countVisiblePixels() } ?: break
            visible = boot.sample(SystemClock.elapsedRealtime(), count)
        }
        visible = false
    }
    if (visible) {
        Surface(
            modifier = Modifier.align(Alignment.Center),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh
        ) {
            Row(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.vm_waiting_display), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
