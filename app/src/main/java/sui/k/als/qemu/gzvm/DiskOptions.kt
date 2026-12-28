package sui.k.als.qemu.gzvm

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import org.json.JSONObject
import sui.k.als.R
import sui.k.als.ui.*
import sui.k.als.Caption

private val caches = listOf("writeback", "writethrough", "none", "directsync")
private val asyncModes = listOf("auto", "threads", "io_uring")
private val discards = listOf("auto", "ignore", "unmap")

data class DiskOptions(
    val scsi: Boolean = false,
    val readOnly: Boolean = false,
    val cache: String = "writeback",
    val aio: String = "auto",
    val discard: String = "auto",
    val queues: Int = 0,
    val limitMiB: Int = 0,
    val ioThreads: Int = 1
) {
    init {
        require(cache in caches && aio in asyncModes && discard in discards)
        require(queues in 0..64 && limitMiB >= 0)
        require(ioThreads == 1 || ioThreads == 2 || ioThreads == 4)
    }
    fun json() = JSONObject().put("scsi", scsi).put("readOnly", readOnly).put("cache", cache)
        .put("aio", aio).put("discard", discard).put("queues", queues).put("limitMiB", limitMiB).put("ioThreads", ioThreads)
    constructor(j: JSONObject) : this(
        j.optBoolean("scsi"),
        j.optBoolean("readOnly"),
        j.optString("cache", "writeback"),
        j.optString("aio", "auto"),
        j.optString("discard", "auto"),
        j.optInt("queues"),
        j.optInt("limitMiB"),
        j.optInt("ioThreads", 1)
    )
}

internal fun QemuGzvmConfig.options(i: Int) = diskOptions.getOrNull(i) ?: DiskOptions()

@Composable
internal fun DiskSettings(path: String, opt: DiskOptions, iothread: Boolean, windows: Boolean, change: (DiskOptions) -> Unit) {
    var expanded by remember(path) { mutableStateOf(false) }
    val ctrlName = stringResource(if (!windows && opt.scsi) R.string.disk_opt_scsi_name else R.string.disk_opt_blk_name)
    TextButton({ expanded = !expanded }) {
        Text(if (expanded) stringResource(R.string.disk_opt_collapse) else stringResource(R.string.disk_opt_expand, ctrlName))
    }
    if (!expanded) return
    if (!windows) ALSSwitchRow(stringResource(R.string.disk_opt_scsi), checked = opt.scsi) { change(opt.copy(scsi = it)) }
    if (!windows && opt.scsi) Caption(stringResource(R.string.disk_opt_scsi_hint))
    if (path.gzvmReadOnlyDisk()) Caption(stringResource(R.string.disk_opt_ro_only))
    else ALSSwitchRow(stringResource(R.string.disk_opt_ro), checked = opt.readOnly) { change(opt.copy(readOnly = it)) }
    ALSChoiceField(stringResource(R.string.disk_opt_cache), opt.cache, caches) { change(opt.copy(cache = it)) }
    if (!windows) ALSChoiceField(stringResource(R.string.disk_opt_aio), opt.aio, asyncModes) { change(opt.copy(aio = it)) }
    if (!windows) ALSChoiceField(stringResource(R.string.disk_opt_discard), opt.discard, discards) { change(opt.copy(discard = it)) }
    if (!windows) ALSChoiceField(stringResource(R.string.disk_opt_queues), opt.queues.toString(), listOf("0", "1", "2", "4", "8", "16", "32", "64")) { change(opt.copy(queues = it.toInt())) }
    if (!windows && iothread && !opt.scsi) {
        ALSChoiceField(stringResource(R.string.disk_opt_iothreads), opt.ioThreads.toString(), listOf("1", "2", "4")) { change(opt.copy(ioThreads = it.toInt())) }
        Caption(stringResource(R.string.disk_opt_iothreads_hint))
    }
    ALSTextField(stringResource(R.string.disk_opt_limit), if (opt.limitMiB == 0) "" else opt.limitMiB.toString(), numeric = true) {
        if (it.isBlank()) change(opt.copy(limitMiB = 0)) else it.toIntOrNull()?.takeIf { v -> v > 0 }?.let { v -> change(opt.copy(limitMiB = v)) }
    }
    TextButton({ change(DiskOptions()) }) { Text(stringResource(R.string.disk_opt_reset)) }
}
