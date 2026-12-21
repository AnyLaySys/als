package sui.k.als.qemu.gzvm

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import sui.k.als.R
import sui.k.als.qemu.vm.QemuConfigScreen
import sui.k.als.qemu.vm.QemuEditorChange

@Composable
fun QemuGzvmScreen(
    started: Boolean,
    onCreate: (QemuGzvmConfig) -> Unit,
    onDisplay: () -> Unit,
    onConsole: () -> Unit,
    onStop: () -> Unit,
    onBack: () -> Unit,
    onKeyboardSettingsChange: (Boolean, Boolean) -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val profile = androidx.compose.runtime.remember {
        (context as? android.app.Activity)?.intent?.getStringExtra("profile")
            ?.let { runCatching { GzvmProfile(it) }.getOrNull() } ?: defaultProfile
    }
    MachineEditor(profile,onCreate,onBack)
}
