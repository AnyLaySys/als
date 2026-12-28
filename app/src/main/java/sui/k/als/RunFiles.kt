package sui.k.als

import android.content.Context
import java.io.File
import org.json.JSONObject
import sui.k.als.qemu.vm.VMLaunch

internal class RunFiles(val base: File) {
    val system = base.name == "system" && base.parentFile?.name == "logs"
    val legacy = false
    val run = base.name
    val meta = base.resolve("run.json")
    val pin = base.resolve("pin")
    val note = base.resolve("note")
    val owner = if (system) null else base.parentFile?.name
    val started by lazy { metadata().optLong("started", base.lastModified()) }

    fun metadata() = if (system || !meta.exists()) JSONObject() else JSONObject(meta.readText())
    fun channels() = (if (system) systemLabels else labels).keys.map { base.resolve("$it.log") }
        .filter { it.length() > 0 || File(it.path + ".1").length() > 0 }

    fun parts() = channels().flatMap { listOf(File(it.path + ".1"), it) }.filter { it.isFile }
    fun bytes() = parts().sumOf { it.length() }

    fun start(vm: VMLaunch) {
        base.mkdirs()
        val config = JSONObject(vm.configuration)
        val request = base.parentFile!!.resolve("next")
        val mode = if (request.isFile && request.renameTo(base.resolve("capture"))) base.resolve("capture").readText() else ""
        val ctx = ALSApplication.instance
        write(
            JSONObject()
                .put("run", run)
                .put("id", owner)
                .put("name", config.optString("name"))
                .put("version", ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName)
                .put("capture", mode)
                .put("started", System.currentTimeMillis())
                .put("backend", vm.backend.name)
                .put("width", vm.width)
                .put("height", vm.height)
                .put("state", "starting")
        )
        labels.keys.forEach { base.resolve("$it.log").createNewFile() }
    }

    fun update(change: JSONObject.() -> Unit) = write(metadata().apply(change))

    private fun write(data: JSONObject) {
        base.mkdirs()
        val tmp = File.createTempFile("run", ".tmp", base)
        tmp.writeText(data.toString(2))
        // A root worker updates args before handing the journal back to the application.
        if (android.system.Os.geteuid() == 0) {
            val uid = ALSApplication.instance.applicationInfo.uid
            android.system.Os.chown(tmp.path, uid, uid)
        }
        android.system.Os.rename(tmp.path, meta.path)
    }

    fun finish(result: String) {
        base.resolve("startup.log").appendText("${System.currentTimeMillis()} I/Manager: $result\n")
        update {
            put("ended", System.currentTimeMillis())
            put("result", result)
            put(
                "state", when (result) {
                    "Stopped" -> "stopped"
                    "Restarting" -> "restart"
                    else -> "failed"
                }
            )
        }
    }

    companion object {
        val systemLabels = mapOf(
            "app" to "App",
            "service" to "Service",
            "native" to "Native",
            "crash" to "Crash"
        )
        val modes = linkedMapOf(
            "off" to "Off",
            "boot" to "Boot",
            "network" to "Network",
            "io" to "Disk I/O",
            "display" to "Display",
            "cpu" to "CPU",
            "serial" to "Serial output",
            "kernel" to "Kernel GZVM"
        )
        val labels = linkedMapOf(
            "startup" to "Startup & exit",
            "qemu" to "VM runtime",
            "network" to "Network",
            "storage" to "Disk & media",
            "display" to "Display",
            "audio" to "Audio",
            "crash" to "Crash",
            "serial" to "Serial",
            "trace" to "Trace",
            "kernel" to "Kernel GZVM"
        )

        fun systemLabel(ctx: Context, key: String): String = when (key) {
            "app" -> ctx.getString(R.string.log_sys_app)
            "service" -> ctx.getString(R.string.log_sys_service)
            "native" -> ctx.getString(R.string.log_sys_native)
            "crash" -> ctx.getString(R.string.log_sys_crash)
            else -> ctx.getString(R.string.log_legacy)
        }

        fun modeLabel(ctx: Context, key: String): String = when (key) {
            "off" -> ctx.getString(R.string.log_cap_off)
            "boot" -> ctx.getString(R.string.log_cap_boot)
            "network" -> ctx.getString(R.string.log_cap_network)
            "io" -> ctx.getString(R.string.log_cap_io)
            "display" -> ctx.getString(R.string.log_cap_display)
            "cpu" -> ctx.getString(R.string.log_cap_cpu)
            "serial" -> ctx.getString(R.string.log_cap_serial)
            "kernel" -> ctx.getString(R.string.log_cap_kernel)
            else -> key
        }

        fun channelLabel(ctx: Context, key: String): String = when (key) {
            "startup" -> ctx.getString(R.string.log_ch_startup)
            "qemu" -> ctx.getString(R.string.log_ch_qemu)
            "network" -> ctx.getString(R.string.log_ch_network)
            "storage" -> ctx.getString(R.string.log_ch_storage)
            "display" -> ctx.getString(R.string.log_ch_display)
            "audio" -> ctx.getString(R.string.log_ch_audio)
            "crash" -> ctx.getString(R.string.log_ch_crash)
            "serial" -> ctx.getString(R.string.log_ch_serial)
            "trace" -> ctx.getString(R.string.log_ch_trace)
            "kernel" -> ctx.getString(R.string.log_ch_kernel)
            else -> ctx.getString(R.string.log_legacy)
        }

        fun forSystem(): RunFiles = RunFiles(AppPaths.systemLogsDir())

        fun forVM(vm: VMLaunch): RunFiles =
            RunFiles(AppPaths.vmRunLogDir(vm.profileId ?: "local", vm.runId))

        fun all(vmLogsRoot: File = AppPaths.vmLogsDir()): List<RunFiles> {
            return vmLogsRoot.listFiles().orEmpty().flatMap { vm ->
                vm.listFiles().orEmpty().filter { it.resolve("run.json").isFile }
            }.map(::RunFiles)
        }
    }
}
