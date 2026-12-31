package sui.k.als

import android.content.*
import android.os.*
import android.content.res.Configuration
import android.view.Display
import androidx.activity.*
import androidx.activity.compose.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.text.font.*
import sui.k.als.ui.*
import sui.k.als.qemu.vm.visibleActivities

const val CODE_FONT_ASSET = "GoogleSansCode.ttf"

val localFont = staticCompositionLocalOf<FontFamily> { FontFamily.Default }

// Keep the current resolution, including on external displays. The instantaneous
// render rate can be halved while idle and is not the panel's upper limit.
internal fun Display.peakRefreshRate(): Float {
    val current = mode
    return supportedModes.filter {
        it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight
    }.maxOfOrNull { it.refreshRate } ?: current.refreshRate
}

class MainActivity : ComponentActivity() {
    private var duplicateLauncher = false
    private val destination
        get() = intent.getStringExtra("destination")?.let {
            runCatching { Destination.valueOf(it) }.getOrNull()
        } ?: Destination.Backends

    override fun dump(prefix: String, fd: java.io.FileDescriptor?, writer: java.io.PrintWriter, args: Array<out String>?) {
        super.dump(prefix, fd, writer, args)
        writer.println("${prefix}ALS manager ${ManagerService.diagnostics(this)}")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Some launchers push another home page over the running display.
        // Keep explicit navigation and restored pages, even in the same task.
        duplicateLauncher = savedInstanceState == null && !isTaskRoot &&
            intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER) &&
            !intent.hasExtra("destination")
        if (duplicateLauncher) {
            finish()
            return
        }
        Log.info("ALS", "MainActivity created")
        val destination = destination
        ManagerService.autoStart(this)
        setContent {
            val font = FontFamily.Default
            var showSplash by rememberSaveable { mutableStateOf(destination == Destination.Backends) }
            CompositionLocalProvider(localFont provides font) {
                ALSTheme {
                    val manager by ManagerService.status.collectAsState()
                    if (showSplash) {
                        Splash { showSplash = false }
                    } else if (manager == ManagerService.Status.Starting) {
                        Surface(Modifier.fillMaxSize()) {
                            Column(verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(stringResource(R.string.daemon_manager_title))
                                Text(stringResource(R.string.vm_status_starting))
                                LinearProgressIndicator()
                            }
                        }
                    } else {
                        Hub(destination) {
                            startActivity(Intent(this, MainActivity::class.java).putExtra("destination", it.name))
                        }
                    }
                }
            }
        }
    }

    private fun requestPeakRefreshRate() {
        val rate = display?.peakRefreshRate() ?: return
        val params = window.attributes
        if (rate > 0f && rate.isFinite() && params.preferredRefreshRate != rate) {
            params.preferredRefreshRate = rate
            window.attributes = params
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        requestPeakRefreshRate()
    }

    override fun onStart() {
        super.onStart()
        visibleActivities++
    }

    override fun onStop() {
        visibleActivities--
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        requestPeakRefreshRate()
        if (destination == Destination.Display) sui.k.als.qemu.vm.VMRuntime.displayResumed = true
    }

    override fun onPause() {
        if (destination == Destination.Display) sui.k.als.qemu.vm.VMRuntime.displayResumed = false
        super.onPause()
    }

    override fun onDestroy() {
        if (!duplicateLauncher && destination == Destination.Backends &&
            isFinishing && !sui.k.als.qemu.vm.VMRuntime.busy
        ) {
            HubState.close()
        }
        Log.info("ALS", "MainActivity destroyed")
        super.onDestroy()
    }
}
