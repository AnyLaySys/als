package sui.k.als.qemu.gzvm

import sui.k.als.R
import android.app.Activity
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import sui.k.als.*
import sui.k.als.media
import sui.k.als.ui.*
import sui.k.als.qemu.vm.*

@Composable
internal fun MachineEditor(profile: GzvmProfile, start: (QemuGzvmConfig) -> Unit, back: () -> Unit) {
    val context = LocalContext.current as Activity
    val source = context.intent.getStringExtra("source")
    var initial by rememberSaveable { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        if (initial == null) runCatching {
            withContext(Dispatchers.IO) {
                when {
                    source == null -> profile.load(context)
                    source.startsWith("copy:") -> GzvmProfile(source.drop(5)).load(context)
                        .let { it.copy(name = context.getString(R.string.profile_copy, it.name)) }
                    source.startsWith("json:") -> {
                        val path = quote(source.drop(5))
                        val data = rootRead("test -f $path && head -c 65537 $path")
                        require(data.toByteArray().size <= 65536) { context.getString(R.string.ed_err_json_size) }
                        parseQemuGzvmConfigJson(data)
                    }
                    else -> QemuGzvmConfig(
                        name = "",
                        disk = source == "disk",
                        cdrom = source == "iso",
                        cdromFirst = source == "iso",
                        isoPaths = if (source == "iso") listOf("") else emptyList(),
                        extraArgs = listOf("-usb")
                    )
                }.toQemuGzvmJson()
            }
        }.onSuccess { initial = it }.onFailure { error = it.toString() }
    }
    if (error.isNotEmpty()) AlertDialog(
        { error = ""; if (initial == null) back() },
        title = { Text(stringResource(R.string.ed_check_config)) },
        text = { Text(error) },
        confirmButton = {
            TextButton({ error = ""; if (initial == null) back() }) { Text(stringResource(R.string.action_close)) }
        }
    )
    val base = remember(initial) { initial?.let(::parseQemuGzvmConfigJson) } ?: return
    var cfg by rememberSaveable(stateSaver = Saver<QemuGzvmConfig, String>({ it.toQemuGzvmJson() }, { parseQemuGzvmConfigJson(it) })) { mutableStateOf(base) }
    var cpu by rememberSaveable { mutableStateOf(base.cpuCores.toString()) }
    var ram by rememberSaveable { mutableStateOf(base.memMiB.toString()) }
    var width by rememberSaveable { mutableStateOf(base.width.toString()) }
    var height by rememberSaveable { mutableStateOf(base.height.toString()) }
    var vram by rememberSaveable { mutableStateOf(if (base.kbaseVramMiB > 0) base.kbaseVramMiB.toString() else "") }
    var customVram by rememberSaveable { mutableStateOf(base.kbaseVramMiB !in listOf(0, 2048, 4096, 6144, 8192)) }
    var mtu by rememberSaveable { mutableStateOf(base.networkMtu.toString()) }
    val oldPorts = base.tcpForwards.entries.joinToString(",") { it.key.toString() + ":" + it.value }
    var ports by rememberSaveable { mutableStateOf(oldPorts) }
    val flags = listOf("-usb", "-mem-prealloc", "-no-reboot", "-nodefaults", "-no-user-config")
    val original = remember(base) {
        val map = mutableMapOf<String, String>()
        val iter = base.extraArgs.iterator()
        while (iter.hasNext()) {
            val k = iter.next()
            val v = if (k in flags) "1" else iter.next()
            map[k] = map[k]?.let { it + "\n" + v } ?: v
        }
        map
    }
    var args by rememberSaveable { mutableStateOf(HashMap(original)) }
    fun set(k: String, v: String) {
        args = HashMap(args).apply { if (v.isBlank()) remove(k) else put(k, v) }
    }
    var discard by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf("") }
    var section by rememberSaveable {
        mutableStateOf(
            context.intent.getStringExtra("section") ?: when (source) {
                "kernel" -> "boot"
                "iso", "disk" -> "storage"
                else -> ""
            }
        )
    }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        cfg = cfg.copy(audioInput = ok, audioOutput = ok || cfg.audioOutput)
    }
    fun leave() {
        val baseVram = if (base.kbaseVramMiB > 0) base.kbaseVramMiB.toString() else ""
        if (cfg != base || original != args || ports != oldPorts || mtu != base.networkMtu.toString() || cpu != base.cpuCores.toString() || ram != base.memMiB.toString() ||
            width != base.width.toString() || height != base.height.toString() || vram != baseVram
        ) discard = true else back()
    }
    fun up() {
        if (section.isNotEmpty() && !context.intent.hasExtra("section")) section = "" else leave()
    }
    BackHandler { up() }
    fun commit(mode: Int) {
        discard = false
        runCatching {
            fun positive(s: String, label: String) =
                s.toIntOrNull()?.takeIf { it > 0 } ?: error(context.getString(R.string.ed_err_positive, label))
            val routes = mutableMapOf<Int, Int>()
            if (ports.isNotBlank()) {
                require(cfg.networks.first() == "nat") { context.getString(R.string.ed_err_fwd_nat) }
                ports.split(",").forEach {
                    val pair = it.trim().split(":")
                    require(pair.size == 2) { context.getString(R.string.ed_err_fwd_pair) }
                    val h = positive(pair[0], context.getString(R.string.net_editor_fwd_host))
                    require(h !in routes) { context.getString(R.string.ed_err_fwd_dup) }
                    routes[h] = positive(pair[1], context.getString(R.string.net_editor_fwd_guest))
                }
            }
            val vramVal = if (vram.isBlank() || vram.trim() == "0") 0 else positive(vram, context.getString(R.string.ed_vram_limit)).also {
                require(it in 512..16384) { context.getString(R.string.ed_err_vram_range) }
            }
            val mtuVal = positive(mtu, "MTU").also {
                require(it in 1280..1500) { context.getString(R.string.ed_err_mtu_range) }
            }
            val extra = if (args == original) base.extraArgs else args.toSortedMap().flatMap { (k, v) ->
                if (k in flags) listOf(k) else v.lines().filter(String::isNotBlank).flatMap { listOf(k, it) }
            }
            val c = cfg.copy(
                cpuCores = positive(cpu, "CPU"),
                memMiB = positive(ram, context.getString(R.string.memory_mib)),
                width = positive(width, context.getString(R.string.width)),
                height = positive(height, context.getString(R.string.height)),
                networkMtu = mtuVal,
                kbaseVramMiB = vramVal,
                extraArgs = extra,
                tcpForwards = routes,
                name = cfg.name.trim()
            )
            require(c.media().distinct().size == c.media().size) { context.getString(R.string.ed_err_dup_media) }
            require(c.name.isNotEmpty()) { context.getString(R.string.ed_err_empty_name) }
            require(c.validPaths()) { context.getString(R.string.ed_err_abs_path) }
            val checked = parseQemuGzvmConfigJson(c.toQemuGzvmJson())
            if (mode == 2) {
                preview = checked.toQemuGzvmArgs(profile = profile.id).joinToString("\n"); return
            }
            require(VMRuntime.find(profile.id)?.busy != true) { context.getString(R.string.ed_err_stop_first) }
            if (mode == 1) require(c.media().isNotEmpty() || "-kernel" in args) { context.getString(R.string.ed_err_no_boot) }
            profile.save(context, checked)
            if (mode == 1) start(checked)
            back()
        }.onFailure { error = it.message ?: it.toString() }
    }
    if (discard) AlertDialog(
        { discard = false },
        title = { Text(stringResource(R.string.ed_save_changes_title)) },
        confirmButton = { TextButton({ commit(0) }) { Text(stringResource(R.string.action_save)) } },
        dismissButton = {
            Row {
                TextButton(back) { Text(stringResource(R.string.action_discard)) }
                TextButton({ discard = false }) { Text(stringResource(R.string.action_continue_edit)) }
            }
        }
    )
    if (preview.isNotEmpty()) AlertDialog(
        { preview = "" },
        title = { Text(stringResource(R.string.ed_preview_title)) },
        text = {
            SelectionContainer { Text(preview, Modifier.verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodySmall) }
        },
        confirmButton = { TextButton({ preview = "" }) { Text(stringResource(R.string.action_close)) } }
    )
    val isRunning = VMRuntime.find(profile.id)?.busy == true
    val sectionTitle = when (section) {
        "storage" -> stringResource(R.string.ed_sec_storage)
        "boot" -> stringResource(R.string.ed_sec_boot)
        "network" -> stringResource(R.string.ed_sec_network)
        "display" -> stringResource(R.string.ed_sec_display)
        "audio" -> stringResource(R.string.ed_sec_audio)
        "advanced" -> stringResource(R.string.ed_sec_advanced)
        else -> stringResource(if (source == null) R.string.ed_title_edit else R.string.ed_title_new)
    }
    ALSScaffold(sectionTitle, subtitle = cfg.name.takeIf { section.isNotEmpty() }, onBack = { up() }, actions = {
        TextButton({ commit(2) }) { Text(stringResource(R.string.ed_preview_cmd)) }
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().imePadding()) {
            key(section) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (isRunning) {
                        Text(
                            stringResource(R.string.ed_running_banner),
                            Modifier.fillMaxWidth()
                                .background(MaterialTheme.colorScheme.errorContainer, androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                    if (section.isEmpty()) {
                        val hostCores = remember { Runtime.getRuntime().availableProcessors() }
                        val hostMemMiB = remember {
                            runCatching {
                                java.io.File("/proc/meminfo").useLines { lines ->
                                    lines.first { it.startsWith("MemTotal:") }.split(Regex("\\s+"))[1].toLong() / 1024
                                }.toInt()
                            }.getOrDefault(0)
                        }
                        Caption(
                            if (hostMemMiB > 0) stringResource(R.string.ed_basic_info_mem, hostCores, hostMemMiB / 1024)
                            else stringResource(R.string.ed_basic_info_cores, hostCores)
                        )
                        ALSTextField(stringResource(R.string.ed_vm_name), cfg.name) { cfg = cfg.copy(name = it) }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            ALSTextField(stringResource(R.string.ed_vcpu), cpu, Modifier.weight(1f), numeric = true) { cpu = it }
                            ALSTextField(stringResource(R.string.ed_ram_mib), ram, Modifier.weight(1f), numeric = true) { ram = it }
                        }
                        Caption(stringResource(R.string.ed_devices_boot))
                    }
                    @Composable fun group(key: String, title: String, note: String, body: @Composable () -> Unit) {
                        if (section == key) body()
                        else if (section.isEmpty()) Entry(
                            when (key) {
                                "storage" -> R.drawable.storage
                                "boot" -> R.drawable.power
                                "network" -> R.drawable.topology
                                "audio" -> R.drawable.sound_vm
                                "display" -> R.drawable.machines
                                else -> R.drawable.controls
                            },
                            title,
                            note
                        ) { section = key }
                    }
                    @Composable fun path(t: String, v: String, iso: Boolean? = null, f: (String) -> Unit) {
                        ALSTextField(t, v, path = true, trailing = { ImagePicker(iso, v, select = f) }, onValueChange = f)
                    }
                    Panel {
                        fun changeDevices(next: QemuGzvmConfig) {
                            val before = cfg.devices()
                            val after = next.devices()
                            val order = cfg.priority().mapNotNull { key ->
                                after.entries.firstOrNull { it.value == before[key] }?.key ?: key.takeIf { it in after && before.size == after.size }
                            }.distinct()
                            cfg = next.copy(bootOrder = if (order.isEmpty() && cfg.bootOrder != emptyList<String>()) null else order)
                        }
                        group("storage", stringResource(R.string.ed_sec_storage), cfg.media().joinToString { it.substringAfterLast('/') }.ifEmpty { stringResource(R.string.ed_no_media) }) {
                            for (cd in listOf(false, true)) {
                                val t = stringResource(if (cd) R.string.ed_iso_ro else R.string.ed_vdisk)
                                val files = if (cd) cfg.isoPaths else cfg.diskPaths
                                fun replace(list: List<String>) {
                                    changeDevices(
                                        if (cd) cfg.copy(isoPaths = list, cdrom = list.isNotEmpty())
                                        else cfg.copy(
                                            diskPaths = list,
                                            disk = list.isNotEmpty(),
                                            diskOptions = list.mapIndexed { idx, path ->
                                                val old = files.indexOf(path)
                                                if (old >= 0) cfg.options(old) else if (list.size == files.size) cfg.options(idx) else DiskOptions()
                                            }
                                        )
                                    )
                                }
                                val enabled = if (cd) cfg.cdrom else cfg.disk
                                ALSSwitchRow(t, checked = enabled) { on ->
                                    changeDevices(if (cd) cfg.copy(cdrom = on) else cfg.copy(disk = on))
                                    if (on && files.isEmpty()) replace(listOf(""))
                                }
                                if (enabled) {
                                    files.forEachIndexed { i, v ->
                                        val pos = cfg.priority().indexOf(cfg.devices().entries.find { it.value == v }?.key.orEmpty())
                                        Caption(if (pos < 0) stringResource(R.string.ed_mounted_only) else stringResource(R.string.ed_boot_order_n, pos + 1))
                                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                            Box(Modifier.weight(1f)) { path(t + " " + (i + 1), v, cd) { s -> replace(files.toMutableList().apply { set(i, s) }) } }
                                        }
                                        Row {
                                            if (i > 0) TextButton({ replace(files.toMutableList().apply { add(i - 1, removeAt(i)) }) }) { Text(stringResource(R.string.action_move_up)) }
                                            if (i < files.lastIndex) TextButton({ replace(files.toMutableList().apply { add(i + 1, removeAt(i)) }) }) { Text(stringResource(R.string.action_move_down)) }
                                            TextButton({ replace(files.filterIndexed { j, _ -> i != j }) }) { Text(stringResource(R.string.ed_unmount)) }
                                        }
                                        if (!cd && v.isNotBlank()) DiskSettings(v, cfg.options(i), cfg.iothread) { o ->
                                            cfg = cfg.copy(diskOptions = files.indices.map { if (it == i) o else cfg.options(it) })
                                        }
                                    }
                                    TextButton({ replace(files + "") }) { Text(stringResource(if (cd) R.string.ed_add_iso else R.string.ed_add_disk)) }
                                }
                            }
                            if (cfg.disk || cfg.cdrom) ALSSwitchRow(stringResource(R.string.ed_iothread), checked = cfg.iothread) { cfg = cfg.copy(iothread = it) }
                        }
                        group(
                            "boot",
                            stringResource(R.string.ed_sec_boot),
                            args["-kernel"]?.substringAfterLast('/') ?: cfg.priority().mapNotNull { cfg.devices()[it]?.substringAfterLast('/') }.joinToString(" → ").ifEmpty { stringResource(R.string.ed_uefi_default) }
                        ) {
                            val order = cfg.priority()
                            val devices = cfg.devices()
                            fun setOrder(ids: List<String>) {
                                cfg = cfg.copy(bootOrder = ids, cdromFirst = ids.firstOrNull()?.startsWith("cd") == true)
                            }
                            Caption(stringResource(R.string.ed_boot_order_hint))
                            (order + devices.keys.filterNot { it in order }).forEach { key ->
                                val i = order.indexOf(key)
                                Line((if (i < 0) "—" else (i + 1).toString()) + "   " + devices.getValue(key).substringAfterLast('/'), key) {
                                    if (i > 0) TextButton({ setOrder(order.toMutableList().apply { add(i - 1, removeAt(i)) }) }) { Text(stringResource(R.string.action_move_up)) }
                                    if (i >= 0) TextButton({ setOrder(order - key) }) { Text(stringResource(R.string.ed_boot_remove)) }
                                    else TextButton({ setOrder(order + key) }) { Text(stringResource(R.string.action_add)) }
                                }
                            }
                            TextButton({ cfg = cfg.copy(bootOrder = null, cdromFirst = false) }) { Text(stringResource(R.string.ed_boot_reset)) }
                            path(stringResource(R.string.ed_firmware), cfg.uefiPath) { cfg = cfg.copy(uefiPath = it) }
                            path(stringResource(R.string.ed_virtio_rom), cfg.efiVirtioRomPath) { cfg = cfg.copy(efiVirtioRomPath = it) }
                            path(stringResource(R.string.ed_linux_kernel), args["-kernel"].orEmpty()) { set("-kernel", it) }
                            if ("-kernel" in args || args.keys.any { it in listOf("-initrd", "-dtb", "-append") }) {
                                for (k in listOf("-initrd", "-dtb")) path(k, args[k].orEmpty()) { set(k, it) }
                                ALSTextField(stringResource(R.string.ed_kernel_args), args["-append"].orEmpty()) { set("-append", it) }
                            }
                            ALSTextField(stringResource(R.string.ed_boot_opt), args["-boot"].orEmpty(), placeholder = "menu=on") { set("-boot", it) }
                            ALSSwitchRow(stringResource(R.string.ed_serial_console), checked = cfg.serial) { cfg = cfg.copy(serial = it) }
                            ALSSwitchRow(stringResource(R.string.ed_no_reboot), checked = "-no-reboot" in args) { set("-no-reboot", if (it) "1" else "") }
                        }
                        val fwdCount = if (ports.isBlank()) 0 else ports.split(",").count { it.isNotBlank() }
                        val netSub = if (!cfg.network) stringResource(R.string.ed_net_disconnected) else buildString {
                            append(cfg.networks.joinToString("  /  ") { networkName(it, context) })
                            if (fwdCount > 0) append("  ·  " + stringResource(R.string.net_vm_forwards_count, fwdCount))
                        }
                        group("network", stringResource(R.string.ed_sec_network), netSub) {
                            ALSSwitchRow(stringResource(R.string.ed_net_enable), checked = cfg.network) { cfg = cfg.copy(network = it) }
                            if (cfg.network) {
                                NetworkFields(cfg, { cfg = it }, mtu, { mtu = it }, ports) { ports = it }
                            }
                        }
                        val vramInt = vram.toIntOrNull() ?: 0
                        val vramLabel = if (vramInt <= 0) stringResource(R.string.ed_vram_auto)
                        else if (vramInt % 1024 == 0) stringResource(R.string.ed_vram_gib, vramInt / 1024)
                        else stringResource(R.string.ed_vram_mib, vramInt)
                        val displaySub = if (cfg.displayDevice == "virtio-gpu-kbase-pci") choiceTitle(cfg.displayDevice, context) + "   ·   " + vramLabel
                        else choiceTitle(cfg.displayDevice, context)
                        group("display", stringResource(R.string.ed_sec_display), displaySub) {
                            ALSChoiceField(stringResource(R.string.display_device), cfg.displayDevice, listOf("virtio-gpu-kbase-pci", "virtio-gpu-gl-pci", "ramfb", "off")) {
                                cfg = cfg.copy(displayDevice = it)
                            }
                            if (cfg.displayDevice == "virtio-gpu-kbase-pci") {
                                val autoLabel = stringResource(R.string.choice_auto)
                                val customLabel = stringResource(R.string.ed_vram_custom)
                                val vramPreset = if (customVram) customLabel else when (vramInt) {
                                    0 -> autoLabel
                                    2048 -> "2 GiB"
                                    4096 -> "4 GiB"
                                    6144 -> "6 GiB"
                                    8192 -> "8 GiB"
                                    else -> customLabel
                                }
                                ALSChoiceField(stringResource(R.string.ed_vram_limit), vramPreset, listOf(autoLabel, "2 GiB", "4 GiB", "6 GiB", "8 GiB", customLabel)) { sel ->
                                    if (sel == customLabel) {
                                        customVram = true
                                        if (vram.isBlank()) vram = "4096"
                                    } else {
                                        customVram = false
                                        vram = when (sel) {
                                            "2 GiB" -> "2048"
                                            "4 GiB" -> "4096"
                                            "6 GiB" -> "6144"
                                            "8 GiB" -> "8192"
                                            else -> ""
                                        }
                                    }
                                }
                                if (customVram) {
                                    ALSTextField(stringResource(R.string.ed_vram_custom_mib), vram, numeric = true, placeholder = "512–16384") { vram = it }
                                }
                                ALSChoiceField(stringResource(R.string.ed_kbase_hostmem), "${cfg.kbaseHostMemMiB}M", listOf("256M", "512M", "1024M")) {
                                    cfg = cfg.copy(kbaseHostMemMiB = it.removeSuffix("M").toIntOrNull() ?: 256)
                                }
                                Caption(stringResource(R.string.ed_kbase_hint))
                            }
                            if (cfg.displayDevice == "virtio-gpu-kbase-pci" || cfg.displayDevice == "virtio-gpu-gl-pci") {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ALSTextField(stringResource(R.string.width), width, Modifier.weight(1f), numeric = true) { width = it }
                                    ALSTextField(stringResource(R.string.height), height, Modifier.weight(1f), numeric = true) { height = it }
                                }
                                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    TextButton({ width = QemuResolution.width.toString(); height = QemuResolution.height.toString() }) {
                                        Text(stringResource(R.string.ed_res_default, QemuResolution.width, QemuResolution.height))
                                    }
                                    TextButton({ width = "1280"; height = "720" }) { Text("720p") }
                                    TextButton({ width = "1920"; height = "1080" }) { Text("1080p") }
                                }
                            }
                        }
                        group("audio", stringResource(R.string.ed_sec_audio), stringResource(if (cfg.audioOutput) R.string.ed_audio_on_sub else R.string.daemon_off)) {
                            ALSSwitchRow(stringResource(R.string.ed_audio_play), checked = cfg.audioOutput) { cfg = cfg.copy(audioOutput = it, audioInput = it && cfg.audioInput) }
                            ALSSwitchRow(stringResource(R.string.ed_audio_mic), checked = cfg.audioInput) {
                                if (it) mic.launch(android.Manifest.permission.RECORD_AUDIO) else cfg = cfg.copy(audioInput = false)
                            }
                        }
                        group("advanced", stringResource(R.string.ed_sec_advanced), stringResource(R.string.ed_adv_sub)) {
                            ALSSwitchRow(stringResource(R.string.ed_usb_bus), stringResource(R.string.ed_usb_bus_sub), "-usb" in args) { set("-usb", if (it) "1" else "") }
                            for ((k, resId) in listOf(
                                "-mem-prealloc" to R.string.ed_mem_prealloc,
                                "-nodefaults" to R.string.ed_nodefaults,
                                "-numa" to R.string.ed_numa
                            )) {
                                ALSSwitchRow(stringResource(resId), null, k in args) { set(k, if (!it) "" else if (k == "-numa") "node" else "1") }
                            }
                            ALSChoiceField(
                                stringResource(R.string.ed_watchdog),
                                args["-watchdog-action"] ?: "off",
                                listOf("off", "reset", "shutdown", "poweroff", "pause", "debug", "none")
                            ) { set("-watchdog-action", if (it == "off") "" else it) }
                            for ((k, resId) in listOf(
                                "-name" to R.string.ed_qemu_name,
                                "-uuid" to null,
                                "-rtc" to R.string.ed_rtc,
                                "-seed" to R.string.ed_seed,
                                "-msg" to R.string.ed_msg,
                                "-global" to R.string.ed_global
                            )) {
                                ALSTextField(resId?.let { stringResource(it) } ?: "UUID", args[k].orEmpty(), singleLine = k != "-global") { set(k, it) }
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
            Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton({ commit(0) }, Modifier.weight(1f), enabled = !isRunning) { Text(stringResource(R.string.action_save)) }
                Button({ commit(1) }, Modifier.weight(1.5f), enabled = !isRunning) { Text(stringResource(R.string.ed_save_and_start)) }
            }
        }
    }
}
