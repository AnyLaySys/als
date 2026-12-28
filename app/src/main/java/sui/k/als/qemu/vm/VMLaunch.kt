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
// Only the VM's original launch data crosses the process boundary. UI PTYs and Surfaces expire.
internal fun VMLaunch.encode() = org.json.JSONObject()
    .put("width", width).put("height", height).put("workDir", workDir)
    .put("backend", backend.name).put("configuration", configuration)
    .put("hideKeyboard", hideKeyboard).put("softKeyboard", softKeyboard)
    .put("profileId", profileId).put("runId", runId)

internal fun decodeLaunch(data: org.json.JSONObject) = VMLaunch(
    width = data.getInt("width"), height = data.getInt("height"),
    workDir = data.getString("workDir"), backend = VMBackend.valueOf(data.getString("backend")),
    configuration = data.getString("configuration"), hideKeyboard = data.getBoolean("hideKeyboard"),
    softKeyboard = data.getBoolean("softKeyboard"),
    profileId = data.optString("profileId").takeIf { it.isNotEmpty() },
    runId = java.util.UUID.fromString(data.getString("runId")).toString()
)
