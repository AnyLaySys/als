package sui.k.als.qemu.vm

import sui.k.als.qemu.gunyah.*
import sui.k.als.qemu.gzvm.*

internal data class VMLaunch(
    val width: Int,
    val height: Int,
    val workDir: String,
    val backend: VMBackend,
    val configuration: String,
    val hideKeyboard: Boolean = false,
    val softKeyboard: Boolean = false,
    val consolePid: Int = -1,
)

internal data class VMPreparedLaunch(
    val args: Array<String>, val capture: Boolean = false, val preflight: () -> Unit
)

internal fun VMBackend.prepare(configuration: String, allowCapture: Boolean = true): VMPreparedLaunch = when (this) {
    VMBackend.Gunyah -> parseQemuGunyahConfigJson(configuration).let {
        VMPreparedLaunch(it.toQemuGunyahArgs()) { QemuGunyahPreflight.run(it) }
    }

    VMBackend.Gzvm -> parseQemuGzvmConfigJson(configuration).let {
        val config = if (allowCapture) it else it.copy(audioInput = false)
        VMPreparedLaunch(config.toQemuGzvmArgs(), config.audioOutput && config.audioInput) {
            QemuGzvmPreflight.run(config)
        }
    }

}