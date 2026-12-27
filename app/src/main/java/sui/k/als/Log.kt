package sui.k.als

import android.content.*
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
        runCatching { System.loadLibrary("alg") }.onFailure {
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
            if (file.length() + line.length * 4 > 16L * 1024 * 1024) file.renameTo(File(file.path + ".1"))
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
