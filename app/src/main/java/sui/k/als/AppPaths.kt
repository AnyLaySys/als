package sui.k.als

import android.content.Context
import java.io.File

/**
 * Single source of truth for ALS internal app data layout.
 *
 * /data/user/0/sui.k.als/
 * ├── files/
 * │   ├── config/
 * │   │   ├── .layout-v2
 * │   │   ├── app.json
 * │   │   ├── gzvm/<profileId>.json
 * │   │   └── gunyah/config.json
 * │   └── logs/
 * │       ├── system/{app,service,native,crash}.log
 * │       └── vm/<profileId>/<runId>/...
 * └── no_backup/
 *     ├── runtime/
 *     │   ├── sockets/<runId>.{qmp,clip}
 *     │   ├── locks/{firmware.lock,media/<dev-ino>}
 *     │   └── tasks/<taskId>.json
 *     └── staged/
 *         ├── firmware/{edk2-aarch64-gzvm.fd,efi-virtio.rom}
 *         └── gzvm/{gzvm.ko,module.sh,als,policy,origin,module.lock}
 *
 * External user data (/data/local/als/{images,iso,shared,backups,tmp}) is untouched.
 */
internal object AppPaths {
    const val DEFAULT_HOME = "/data/user/0/sui.k.als"
    private const val LAYOUT_MARKER = ".layout-v2"

    private fun appContext(): Context? =
        runCatching { ALSApplication.instance }.getOrNull()

    fun filesRoot(context: Context? = appContext()): File =
        context?.filesDir ?: File("$DEFAULT_HOME/files")

    fun noBackupRoot(context: Context? = appContext()): File =
        context?.noBackupFilesDir ?: File("$DEFAULT_HOME/no_backup")

    fun configDir(context: Context? = appContext()): File =
        File(filesRoot(context), "config")

    fun appSettingsFile(context: Context? = appContext()): File =
        File(configDir(context), "app.json")

    fun gzvmConfigDir(context: Context? = appContext()): File =
        File(configDir(context), "gzvm")

    fun gunyahConfigFile(context: Context? = appContext()): File =
        File(configDir(context), "gunyah/config.json")

    fun logsRoot(context: Context? = appContext()): File =
        File(filesRoot(context), "logs")

    fun systemLogsDir(context: Context? = appContext()): File =
        File(logsRoot(context), "system")

    fun vmLogsDir(context: Context? = appContext()): File =
        File(logsRoot(context), "vm")

    fun vmRunLogDir(profileId: String, runId: String, context: Context? = appContext()): File =
        File(vmLogsDir(context), "$profileId/$runId")

    fun runtimeDir(context: Context? = appContext()): File =
        File(noBackupRoot(context), "runtime")

    fun socketsDir(context: Context? = appContext()): File =
        File(runtimeDir(context), "sockets")

    fun qmpSocket(runId: String, context: Context? = appContext()): File =
        File(socketsDir(context), "$runId.qmp")

    fun clipSocket(runId: String, context: Context? = appContext()): File =
        File(socketsDir(context), "$runId.clip")

    fun locksDir(context: Context? = appContext()): File =
        File(runtimeDir(context), "locks")

    fun mediaLocksDir(context: Context? = appContext()): File =
        File(locksDir(context), "media")

    fun firmwareLockFile(context: Context? = appContext()): File =
        File(locksDir(context), "firmware.lock")

    fun tasksDir(context: Context? = appContext()): File =
        File(runtimeDir(context), "tasks")

    fun netStateFile(slot: Int, context: Context? = appContext()): File =
        File(runtimeDir(context), "net-state-$slot.json")

    fun stagedDir(context: Context? = appContext()): File =
        File(noBackupRoot(context), "staged")

    fun stagedFirmwareDir(context: Context? = appContext()): File =
        File(stagedDir(context), "firmware")

    fun stagedGzvmDir(context: Context? = appContext()): File =
        File(stagedDir(context), "gzvm")

    @Volatile
    private var needsRootLegacySweep = false

    fun ensureLayout(context: Context) {
        val files = filesRoot(context)
        val noBackup = noBackupRoot(context)
        val marker = File(configDir(context), LAYOUT_MARKER)
        if (!marker.isFile) {
            // Fresh layout reset: wipe legacy internal layout, rewrite clean structure.
            val legacyFiles = listOf(
                File(files, "qemu"),
                File(files, "firmware"),
                File(files, "tasks"),
                File(files, "runs"),
                File(files, "logs"),
                File(files, "app.log"),
                File(files, "app.log.1"),
                File(files, "native.log"),
                File(files, "native.log.1"),
                File(files, "service.log"),
                File(files, "service.log.1"),
                File(files, "crash.log"),
                File(files, "crash.log.1"),
                File(noBackup, "gzvm"),
                File(noBackup, "firmware.lock"),
                File(noBackup, "media-locks"),
            )
            files.listFiles().orEmpty()
                .filter { it.extension in listOf("qmp", "clip") }
                .forEach { if (!it.delete()) needsRootLegacySweep = true }
            legacyFiles.forEach { target ->
                if (target.exists() && !target.deleteRecursively()) {
                    needsRootLegacySweep = true
                }
            }
            for (pref in listOf("media", "journal", "connections", "su")) {
                runCatching { context.deleteSharedPreferences(pref) }
            }
            createDirectories(context)
            marker.writeText("2\n")
        } else {
            createDirectories(context)
            // Detect any lingering legacy dirs from previous root-owned files.
            if (listOf(
                    File(files, "tasks"),
                    File(files, "qemu"),
                    File(files, "firmware"),
                    File(noBackup, "gzvm"),
                    File(noBackup, "media-locks"),
                ).any { it.exists() }
            ) {
                needsRootLegacySweep = true
            }
        }
        pruneStaleSockets(context)
    }

    fun createDirectories(context: Context? = appContext()) {
        listOf(
            configDir(context),
            gzvmConfigDir(context),
            gunyahConfigFile(context).parentFile!!,
            systemLogsDir(context),
            vmLogsDir(context),
            socketsDir(context),
            mediaLocksDir(context),
            tasksDir(context),
            stagedFirmwareDir(context),
            stagedGzvmDir(context),
        ).forEach { it.mkdirs() }
    }

    /** Remove leftover UNIX domain sockets and net state files when no VM worker is running. */
    fun pruneStaleSockets(context: Context? = appContext()) {
        if (runCatching { sui.k.als.qemu.vm.VMRuntime.busy }.getOrDefault(false)) return
        socketsDir(context).listFiles().orEmpty()
            .filter { it.extension in listOf("qmp", "clip") }
            .forEach { it.delete() }
        runtimeDir(context).listFiles().orEmpty()
            .filter { it.name.startsWith("net-state-") && it.extension == "json" }
            .forEach { it.delete() }
    }

    /** Clean up any legacy root-owned files/dirs inside app data after su is verified. */
    fun cleanupLegacyWithRoot(suBin: String, context: Context? = appContext()) {
        if (!needsRootLegacySweep) return
        val files = filesRoot(context).path
        val noBackup = noBackupRoot(context).path
        val cmd = """
            rm -rf \
              "$files/qemu" "$files/firmware" "$files/tasks" "$files/runs" \
              "$files"/*.qmp "$files"/*.clip \
              "$files"/app.log* "$files"/native.log* "$files"/service.log* "$files"/crash.log* \
              "$noBackup/gzvm" "$noBackup/firmware.lock" "$noBackup/media-locks"
        """.trimIndent()
        runCatching {
            val p = ProcessBuilder(suBin, "-c", cmd).redirectErrorStream(true).start()
            p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)
        }
        needsRootLegacySweep = false
    }
}
