package sui.k.als

import android.content.*
import android.system.Os
import android.system.OsConstants.*
import java.io.*

internal object Log {
    private lateinit var path: String
    private val lock = Any()
    private var folder: File? = null
    private var installed = false

    fun install(context: Context, run: RunFiles? = null) {
        synchronized(lock) {
            if (installed) {
                return
            }
            folder = run?.base
            val base = folder ?: AppPaths.systemLogsDir(context).also { it.mkdirs() }
            path = (if (folder != null) base.resolve("qemu.log") else base.resolve("native.log")).path
            android.system.Os.setenv("ALS_PRIVATE_LOG", path, true)
            installed = true
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                error("Crash", "uncaught exception on ${thread.name}", error)
                previous?.uncaughtException(thread, error)
            }
            writeLocked(record("I", "ALS", "process started"))
        }
        runCatching { System.load(File(context.applicationInfo.nativeLibraryDir, "libalg.so").path) }.onFailure {
            error("ALS", "native log capture could not load", it)
        }
    }

    fun info(tag: String, message: String) {
        write("I", tag, message)
    }

    fun error(tag: String, message: String, error: Throwable? = null) {
        val detail = if (error == null) message else "$message\n${error.stackTraceText()}"
        write("E", tag, detail)
    }

    // The independent manager has no process-wide log target. Only append
    // to the app-owned file created for this run, even after controller death.
    fun switchEvent(run: RunFiles, message: String, error: Boolean = false) {
        runCatching {
            val file = run.base.resolve("network.log")
            val fd = Os.open(file.path, O_WRONLY or O_APPEND or O_NOFOLLOW or O_NONBLOCK, 0)
            try {
                val stat = Os.fstat(fd)
                check(S_ISREG(stat.st_mode) && stat.st_uid == ALSApplication.instance.applicationInfo.uid)
                if (stat.st_size < 4L * 1024 * 1024) {
                    val line = record(if (error) "E" else "I", "Network", message).toByteArray()
                    Os.write(fd, line, 0, line.size)
                }
            } finally {
                Os.close(fd)
            }
        }.onFailure { android.util.Log.w("ALS", "Cannot append switch event", it) }
    }

    fun flush() = Unit

    private fun write(level: String, tag: String, message: String) {
        synchronized(lock) {
            if (installed) writeLocked(record(level, tag, message), tag)
        }
    }

    private fun writeLocked(line: String, tag: String = "ALS") {
        val channel = when (tag) {
            "TCP", "Network", "DNS", "DHCP" -> "network"
            "Storage" -> "storage"
            "Display" -> "display"
            "Audio" -> "audio"
            "Crash" -> "crash"
            "Manager" -> "service"
            "QEMU" -> "qemu"
            else -> "startup"
        }
        val file = folder?.resolve("$channel.log") ?: File(path).resolveSibling(
            if (channel == "service" || channel == "crash") "$channel.log" else "app.log"
        )
        runCatching {
            file.parentFile?.mkdirs()
            if (file.length() + line.toByteArray().size > (if (folder == null) 2L else 4L) * 1024 * 1024) file.renameTo(File(file.path + ".1"))
            file.appendText(line)
        }.onFailure { System.err.println(it.message) }
    }

    private fun record(level: String, tag: String, message: String): String =
        "${System.currentTimeMillis()} $level/$tag [${Thread.currentThread().name}]: $message\n"

    private fun Throwable.stackTraceText(): String {
        val output = StringWriter()
        printStackTrace(PrintWriter(output))
        return output.toString()
    }
}
