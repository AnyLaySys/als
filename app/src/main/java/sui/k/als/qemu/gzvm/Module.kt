package sui.k.als.qemu.gzvm

import android.util.AtomicFile
import java.io.File
import sui.k.als.ALSApplication
import sui.k.als.AppPaths
import sui.k.als.Log
import sui.k.als.ui.su

internal object GzvmModule {
    private val app get() = ALSApplication.instance
    private val dir get() = AppPaths.stagedGzvmDir(app)

    @Synchronized
    fun stage() {
        dir.mkdirs()
        for (name in listOf("gzvm.ko", "module.sh", "als")) {
            val target = AtomicFile(File(dir, name))
            val stream = target.startWrite()
            try {
                app.assets.open(name).use { it.copyTo(stream) }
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
        stage()
        val script = File(dir, "module.sh")
        val process = ProcessBuilder(su, "-c", "sh $script apply")
            .redirectErrorStream(true).start()
        val result = process.inputStream.bufferedReader().use { it.readText().trim() }
        Log.info("GZVM-module", result)
        check(process.waitFor() == 0) { "GZVM: $result" }
    }
}
