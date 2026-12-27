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
    val profileId: String? = null,
    val runId: String = java.util.UUID.randomUUID().toString(),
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
        val run = java.util.UUID.fromString(org.json.JSONObject(configuration).getString("_run"))
        sui.k.als.AppPaths.socketsDir().mkdirs()
        val qmp = sui.k.als.AppPaths.qmpSocket(run.toString())
        val clip = sui.k.als.AppPaths.clipSocket(run.toString())
        val args = config.toQemuGzvmArgs(VMNetwork.current.slot, org.json.JSONObject(configuration).getString("_profile")) + arrayOf(
            "-device", "virtio-serial-pci,id=alsserial",
            "-chardev", "socket,id=alsclip,path=${clip.path},server=on,wait=off",
            "-device", "virtserialport,bus=alsserial.0,chardev=alsclip,name=com.redhat.spice.0",
            "-qmp", "unix:${qmp.path},server=on,wait=off")
        VMPreparedLaunch(args, config.audioOutput && config.audioInput) {
            QemuGzvmPreflight.run(config)
        }
    }

}