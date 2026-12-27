package sui.k.als.qemu.gzvm

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.flow.MutableStateFlow
import sui.k.als.qemu.vm.QemuConfigStore
import java.io.File

internal val profileRevision = MutableStateFlow(0L)
internal val defaultProfile = GzvmProfile("config")

internal class GzvmProfile(val id: String) : QemuConfigStore<QemuGzvmConfig> {
    init {
        require(id == "config" || id.matches(Regex("[0-9a-f-]{36}")))
    }

    private fun file(context: Context) = AtomicFile(File(sui.k.als.AppPaths.gzvmConfigDir(context), "$id.json"))
    fun exists(context: Context) = id == "config" || file(context).baseFile.isFile

    override fun load(context: Context): QemuGzvmConfig = synchronized(profileRevision) {
        val source = file(context)
        if (!source.baseFile.exists() && !File(source.baseFile.path + ".bak").exists()) {
            QemuGzvmConfig()
        } else parseQemuGzvmConfigJson(source.readFully().decodeToString())
    }

    override fun save(context: Context, config: QemuGzvmConfig) = synchronized(profileRevision) {
        val target = file(context)
        val out = target.startWrite()
        try {
            out.write(config.toQemuGzvmJson().encodeToByteArray())
            target.finishWrite(out)
        } catch (e: Exception) {
            target.failWrite(out)
            throw e
        }
        profileRevision.value++
        Unit
    }

    fun remove(context: Context) = synchronized(profileRevision) {
        check(id != "config")
        file(context).delete()
        check(!file(context).baseFile.exists())
        profileRevision.value++
    }
}

internal fun profiles(context: Context): List<Pair<GzvmProfile, QemuGzvmConfig?>> {
    val saved = sui.k.als.AppPaths.gzvmConfigDir(context).listFiles().orEmpty()
        .filter { it.name.matches(Regex("[0-9a-f-]{36}[.]json")) }
        .sortedByDescending { it.lastModified() }
        .map { GzvmProfile(it.nameWithoutExtension) }
    return (listOf(defaultProfile) + saved).map { it to runCatching { it.load(context) }.getOrNull() }
}
