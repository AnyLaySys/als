package sui.k.als

import android.content.*
import android.os.*
import java.io.*

internal object Log {
    private lateinit var path: String
    private val lock = Any()
    private lateinit var pending: File
    private external fun appendNative(data: ByteArray): Boolean
    @Volatile private var nativeReady = false
    private var installed = false

    fun install(context: Context, run: java.util.UUID? = null) {
        synchronized(lock) {
            if (installed) {
                return
            }
            path = File(context.filesDir, if (run == null) "als.log" else "runs/$run.log").path
            android.system.Os.setenv("ALS_PRIVATE_LOG", path, true)
            pending = File(context.filesDir, "als.${Process.myPid()}.log.pending")
            if (run == null) {
                runCatching { File(path).delete() }
            }
            pending.delete()
            installed = true
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                error("ALS", "uncaught exception on ${thread.name}", error)
                previous?.uncaughtException(thread, error)
            }
            writeLocked(record("I", "ALS", "process started"))
        }
        runCatching { System.loadLibrary("alg"); nativeReady = true }.onFailure {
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

    fun flush() {
        synchronized(lock) {
            if (installed) {
                flushPendingLocked()
            }
        }
    }

    private fun write(level: String, tag: String, message: String) {
        synchronized(lock) {
            if (installed) {
                writeLocked(record(level, tag, message))
            }
        }
    }

    private fun writeLocked(line: String) {
        if (flushPendingLocked() && append(File(path), line)) {
            return
        }
        append(pending, line)
    }

    private fun flushPendingLocked(): Boolean {
        if (!pending.isFile) {
            return true
        }
        val text = runCatching { pending.readText() }.getOrNull() ?: return false
        if (!append(File(path), text)) {
            return false
        }
        pending.delete()
        return true
    }

    private fun append(file: File, text: String): Boolean = runCatching {
        if (nativeReady && file.path == path) return appendNative(text.toByteArray())
        file.parentFile?.mkdirs()
        FileOutputStream(file, true).bufferedWriter(Charsets.UTF_8).use { it.append(text) }
    }.isSuccess

    private fun record(level: String, tag: String, message: String): String =
        "${System.currentTimeMillis()} $level/$tag [${Thread.currentThread().name}]: $message\n"

    private fun Throwable.stackTraceText(): String {
        val output = StringWriter()
        printStackTrace(PrintWriter(output))
        return output.toString()
    }
}
