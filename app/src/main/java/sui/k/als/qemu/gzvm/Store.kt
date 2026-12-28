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

    internal fun raw(context: Context): QemuGzvmConfig {
        val source = file(context)
        return if (!source.baseFile.exists() && !File(source.baseFile.path + ".bak").exists()) {
            QemuGzvmConfig()
        } else parseQemuGzvmConfigJson(source.readFully().decodeToString())
    }

    override fun load(context: Context): QemuGzvmConfig = synchronized(profileRevision) {
        NetworkProfiles.resolve(context, raw(context), id)
    }

    override fun save(context: Context, config: QemuGzvmConfig) = synchronized(profileRevision) {
        val resolved = NetworkProfiles.resolve(context, config, id)
        NetworkProfiles.pinLegacy(context, resolved.networkId)
        val target = file(context)
        val out = target.startWrite()
        try {
            out.write(resolved.toQemuGzvmJson().encodeToByteArray())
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

internal fun profileFiles(context: Context): List<GzvmProfile> {
    val saved = sui.k.als.AppPaths.gzvmConfigDir(context).listFiles().orEmpty()
        .filter { it.name.matches(Regex("[0-9a-f-]{36}[.]json")) }
        .sortedByDescending { it.lastModified() }
        .map { GzvmProfile(it.nameWithoutExtension) }
    return listOf(defaultProfile) + saved
}

internal data class VmLibrary(
    val machines: List<Pair<GzvmProfile, QemuGzvmConfig?>> = emptyList(),
    val links: Result<List<NetworkProfile>>? = null
) {
    val networks = links?.getOrNull().orEmpty().associate { it.id to it.name }
}

internal fun rawProfiles(context: Context) = profileFiles(context).map { profile ->
    profile to runCatching { profile.raw(context) }.getOrNull()
}

internal fun profiles(context: Context) = vmLibrary(context).machines

internal fun vmLibrary(context: Context): VmLibrary = synchronized(profileRevision) {
    val raw = rawProfiles(context)
    val links = runCatching { NetworkProfiles.readWithProfiles(context, raw) }
    val machines = raw.map { (profile, cfg) ->
        profile to cfg?.let { runCatching { NetworkProfiles.bind(links.getOrThrow(), it, profile.id) }.getOrNull() }
    }
    VmLibrary(machines, links)
}
