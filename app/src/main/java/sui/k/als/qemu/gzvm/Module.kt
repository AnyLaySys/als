package sui.k.als.qemu.gzvm

import android.util.AtomicFile
import java.io.File
import sui.k.als.ALSApplication
import sui.k.als.AppPaths
import sui.k.als.Log

internal object GzvmModule {
    private val app get() = ALSApplication.instance
    private val dir get() = AppPaths.stagedGzvmDir(app)

    // Compare the packaged bytes, including same-version reinstalls. Never trust
    // a timestamp or version code for scripts that may be executed as root.
    private fun identical(name: String, file: File): Boolean {
        if (!java.nio.file.Files.isRegularFile(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) return false
        return try {
            app.assets.open(name).use { source ->
                java.io.DataInputStream(file.inputStream()).use { current ->
                    val expected = ByteArray(32768)
                    val actual = ByteArray(expected.size)
                    while (true) {
                        val n = source.read(expected)
                        if (n < 0) break
                        current.readFully(actual, 0, n)
                        if (!java.util.Arrays.equals(expected, 0, n, actual, 0, n)) return false
                    }
                    current.read() == -1
                }
            }
        } catch (_: java.io.IOException) {
            false
        }
    }

    @Synchronized
    fun stage(force: Boolean = false) {
        dir.mkdirs()
        for (name in listOf("gzvm.ko", "module.sh", "als")) {
            val target = AtomicFile(File(dir, name))
            if (!force && identical(name, target.baseFile)) continue
            val stream = target.startWrite()
            try {
                app.assets.open(name).use { it.copyTo(stream) }
                if (android.system.Os.geteuid() == 0) {
                    val uid = app.applicationInfo.uid
                    android.system.Os.fchown(stream.fd, uid, uid)
                }
                target.finishWrite(stream)
            } catch (e: Exception) {
                target.failWrite(stream)
                throw e
            }
        }
    }

    fun ensureStaged() {
        if (listOf("gzvm.ko", "module.sh", "als").any { !File(dir, it).isFile }) {
            stage()
        }
    }

    fun prepare() {
        stage(force = true)
        val script = File(dir, "module.sh")
        val process = ProcessBuilder("/system/bin/sh", script.path, "apply")
            .redirectErrorStream(true).start()
        val result = process.inputStream.bufferedReader().use { it.readText().trim() }
        Log.info("GZVM-module", result)
        check(process.waitFor() == 0) { "GZVM: $result" }
    }
}
