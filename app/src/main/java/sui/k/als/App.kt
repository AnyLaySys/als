package sui.k.als

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import sui.k.als.qemu.gzvm.*
import sui.k.als.qemu.vm.*
import sui.k.als.ui.*
import java.util.UUID

private val tabRes = listOf(R.string.tab_vms, R.string.tab_disks, R.string.tab_network, R.string.tab_monitor, R.string.tab_manage)
private val icons = listOf(R.drawable.machines, R.drawable.storage, R.drawable.topology, R.drawable.pulse, R.drawable.controls)

internal fun tool(vararg args: String): String {
    GzvmModule.ensureStaged()
    val base = AppPaths.stagedGzvmDir()
    val module = args.first() == "module"
    val path = base.resolve(if (module) "module.sh" else "als")
    val cmd = "sh " + quote(path.path) + " " + args.drop(if (module) 1 else 0).joinToString(" ") { quote(it) }
    val p = ProcessBuilder(su, "-c", cmd).redirectErrorStream(true).start()
    val result = p.inputStream.bufferedReader().use { it.readText() }.trim()
    check(p.waitFor() == 0) { result.ifBlank { appStr(R.string.action_failed) } }
    return result.ifBlank { appStr(R.string.action_done) }
}

@Composable
internal fun Line(title: String, note: String = "", click: (() -> Unit)? = null, end: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().then(if (click != null) Modifier.clickable(onClick = click) else Modifier)
            .heightIn(min = 56.dp).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (note.isNotBlank()) Text(
                note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
        end()
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
fun App(
    onQemuGunyah: () -> Unit,
    active: Boolean,
    onDisplay: () -> Unit,
    onConsole: () -> Unit,
    onStart: (QemuGzvmConfig, String) -> Unit,
    onEdit: (String) -> Unit
) {
    val context = LocalContext.current
    val revision by profileRevision.collectAsState()
    val machines by produceState(emptyList<Pair<GzvmProfile, QemuGzvmConfig?>>(), revision) {
        value = withContext(Dispatchers.IO) { profiles(context) }
    }
    var once by remember { mutableStateOf<Pair<String, QemuGzvmConfig>?>(null) }
    once?.let { (id, c) -> OnceDialog(id, c, { once = null }, onStart) }
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var fromNetwork by rememberSaveable { mutableStateOf(false) }
    var monitorSection by rememberSaveable { mutableIntStateOf(0) }
    var monitorId by rememberSaveable { mutableStateOf("auto") }
    var diskSource by rememberSaveable { mutableStateOf("") }
    var disks by rememberSaveable { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    var resultTitle by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    val states = rememberSaveableStateHolder()
    fun run(title: String = "", action: () -> String) {
        if (working) return
        working = true
        resultTitle = title
        scope.launch {
            result = withContext(Dispatchers.IO) { runCatching(action).getOrElse { it.message ?: it.toString() } }
            working = false
            reload++
        }
    }
    fun inspect(vararg args: String) = run { tool(*args) }
    fun new(source: String) {
        creating = false
        context.startActivity(
            android.content.Intent(context, MainActivity::class.java)
                .putExtra("destination", Destination.Gzvm.name)
                .putExtra("profile", UUID.randomUUID().toString())
                .putExtra("source", source)
        )
    }
    BackHandler(active || tab != 0) {
        if (tab == 3 && fromNetwork) {
            tab = 2; fromNetwork = false
        } else if (tab != 0) tab = 0 else (context as android.app.Activity).moveTaskToBack(true)
    }
    if (disks) {
        DiskTools(diskSource) { disks = false }; return
    }
    val live = VMRuntime.workers.count { it.busy }
    val gz = "gzvm" in backends
    val wide = LocalConfiguration.current.screenWidthDp >= 700
    val tabs = tabRes.map { stringResource(it) }
    Scaffold(bottomBar = {
        if (!wide) NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
            tabs.forEachIndexed { i, label ->
                NavigationBarItem(
                    tab == i,
                    { fromNetwork = false; tab = i },
                    { Icon(painterResource(icons[i]), null) },
                    label = { Text(label) }
                )
            }
        }
    }) { pad ->
        Row(Modifier.padding(pad).fillMaxSize()) {
            if (wide) NavigationRail {
                tabs.forEachIndexed { i, t ->
                    NavigationRailItem(
                        selected = tab == i,
                        onClick = { fromNetwork = false; tab = i },
                        icon = { Icon(painterResource(icons[i]), null) },
                        label = { Text(t) }
                    )
                }
            }
            states.SaveableStateProvider(tab) {
                if (tab == 3) Monitor(
                    machines.associate { it.first.id to it.second?.name },
                    monitorId,
                    { monitorId = it },
                    monitorSection,
                    { monitorSection = it },
                    reload,
                    { reload++ }
                ) { args ->
                    if (args[1] == "delete") confirm = context.getString(R.string.vm_confirm_delete_logs, args.size - 2) to { inspect(*args) }
                    else inspect(*args)
                } else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(18.dp, 16.dp, 18.dp, 28.dp)) {
                    if (tab == 0 || tab == 4) item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(tabs[tab], Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                            if (tab == 0 && gz) Button({ creating = true }) {
                                Icon(painterResource(R.drawable.add), null)
                                Text(stringResource(R.string.action_new))
                            }
                            if (tab >= 2) IconButton({ reload++ }) {
                                Icon(painterResource(R.drawable.refresh_vm), stringResource(R.string.action_refresh))
                            }
                        }
                        if (working) SlowProgress()
                        Spacer(Modifier.height(12.dp))
                    }
                    when (tab) {
                        0 -> {
                            item {
                                if (backends.isEmpty()) TextButton({
                                    scope.launch { runCatching { detect() }.onFailure { result = it.toString() } }
                                }) { Text(stringResource(R.string.vm_no_backend_retry)) }
                                if ("gunyah" in backends && !gz) Button(onQemuGunyah) { Text(stringResource(R.string.vm_open_gunyah_settings)) }
                            }
                            if (gz) items(machines, key = { it.first.id }) { (p, c) ->
                                val w = VMRuntime.find(p.id)
                                val running = w?.busy == true
                                var menu by remember { mutableStateOf(false) }
                                val files = c?.media().orEmpty()
                                val ready = c != null && (files.isNotEmpty() || "-kernel" in c.extraArgs)
                                val failed = w?.state == VMRunState.Failed
                                val status = when (w?.state) {
                                    VMRunState.Starting -> stringResource(R.string.vm_status_starting)
                                    VMRunState.Running -> stringResource(R.string.vm_status_running)
                                    VMRunState.Stopping -> stringResource(R.string.vm_status_stopping)
                                    VMRunState.Failed -> stringResource(R.string.vm_status_failed)
                                    else -> stringResource(if (ready) R.string.vm_status_stopped else R.string.vm_status_unconfigured)
                                }
                                val open = { if (running) { VMRuntime.select(w); onDisplay() } else if (c != null) onEdit(p.id) }
                                Machine(c?.name ?: stringResource(R.string.vm_config_read_error), status, c, files, running, failed, open, menu = {
                                    Box {
                                        IconButton({ menu = true }) { Icon(painterResource(R.drawable.more_vm), stringResource(R.string.vm_more)) }
                                        DropdownMenu(menu, { menu = false }) {
                                            fun close() { menu = false }
                                            @Composable fun option(label: String, f: () -> Unit) {
                                                DropdownMenuItem({ Text(label) }, { close(); f() })
                                            }
                                            if (running) {
                                                if (c?.serial == true) option(stringResource(R.string.vm_menu_serial)) { VMRuntime.select(w); onConsole() }
                                                option(stringResource(R.string.vm_menu_perf)) { monitorId = p.id; monitorSection = 0; tab = 3 }
                                                option(stringResource(R.string.vm_menu_shutdown)) { inspect("shutdown", p.id) }
                                                option(stringResource(R.string.vm_menu_restart)) { inspect("restart", p.id) }
                                                option(stringResource(R.string.vm_menu_force_stop)) {
                                                    confirm = context.getString(R.string.vm_confirm_force_stop) to { inspect("force-stop", p.id) }
                                                }
                                            } else if (c != null) {
                                                option(stringResource(R.string.vm_menu_edit_hw)) { onEdit(p.id) }
                                                if (ready) option(stringResource(R.string.vm_menu_boot_once)) { once = p.id to c }
                                                if (ready) option(stringResource(R.string.vm_menu_start_bg)) { inspect("start", p.id) }
                                                option(stringResource(R.string.vm_menu_clone_cfg)) { new("copy:" + p.id) }
                                                option(stringResource(R.string.vm_menu_backup)) { inspect("tasks", "submit", "backup", p.id, "$alsDir/backups/" + UUID.randomUUID()) }
                                            }
                                            option(stringResource(R.string.vm_menu_launch_cmd)) { inspect("args", p.id) }
                                            option(stringResource(R.string.vm_menu_config_json)) { inspect("export", p.id) }
                                            if (!running && p.id != "config") option(stringResource(R.string.vm_menu_delete_cfg)) {
                                                confirm = context.getString(R.string.vm_confirm_delete_cfg) to { inspect("delete", p.id) }
                                            }
                                        }
                                    }
                                }) {
                                    Button(
                                        { if (running || !ready) open() else onStart(c, p.id) },
                                        enabled = c != null && (running || !ready || live < 2),
                                        shape = RoundedCornerShape(12.dp),
                                        contentPadding = PaddingValues(horizontal = 16.dp)
                                    ) {
                                        Icon(
                                            painterResource(if (running) R.drawable.preview else if (ready) R.drawable.play_vm else R.drawable.controls),
                                            null,
                                            Modifier.size(18.dp)
                                        )
                                        Text("  " + stringResource(if (running) R.string.vm_btn_open else if (ready) R.string.vm_btn_start else R.string.vm_btn_configure))
                                    }
                                }
                            }
                        }
                        1 -> item { DiskShelf(machines, active) { diskSource = it; disks = true } }
                        2 -> item {
                            Networks(machines) { id ->
                                if (VMRuntime.find(id)?.busy == true) {
                                    fromNetwork = true; monitorId = id; monitorSection = 0; tab = 3
                                } else context.startActivity(
                                    android.content.Intent(context, MainActivity::class.java)
                                        .putExtra("destination", Destination.Gzvm.name)
                                        .putExtra("profile", id)
                                        .putExtra("section", "network")
                                )
                            }
                        }
                        4 -> item {
                            val daemon by produceState<DaemonSnapshot?>(null, reload, live) {
                                value = withContext(Dispatchers.IO) { probeDaemonSnapshot() }
                            }
                            val liveWorkers = VMRuntime.workers.filter { it.busy }.map { it.slot to it.pid }
                            DaemonStatusCard(
                                snapshot = daemon,
                                liveWorkers = liveWorkers,
                                showGzvm = gz,
                                onStartManager = {
                                    context.startForegroundService(android.content.Intent(context, ManagerService::class.java))
                                    reload++
                                }
                            )
                            val module by produceState("", reload, live) {
                                value = withContext(Dispatchers.IO) { runCatching { tool("module", "status") }.getOrElse { it.toString() } }
                            }
                            if (gz && module.isBlank()) SlowProgress() else if (gz) Driver(
                                module,
                                !active,
                                { resultTitle = ""; result = module },
                                { k -> confirm = context.getString(R.string.manage_driver_switch_confirm) to { inspect("module", k) } }
                            ) { path -> inspect("module", "import", path) }

                            LanguageCard()

                            Caption(stringResource(R.string.manage_help_section))
                            val guideTitle = stringResource(R.string.manage_cli_guide_title)
                            Panel {
                                Entry(R.drawable.terminal, guideTitle, stringResource(R.string.manage_cli_guide_sub)) {
                                    run(guideTitle) {
                                        context.assets.open(LocaleHelper.cliGuideAsset(context)).bufferedReader().use { it.readText() }
                                    }
                                }
                            }
                            if (gz && "gunyah" in backends) TextButton(onQemuGunyah) { Text("Gunyah") }
                        }
                    }
                }
            }
        }
    }
    var restoring by rememberSaveable { mutableStateOf(false) }
    if (restoring) RestoreDialog({ restoring = false }) { source ->
        restoring = false
        inspect("tasks", "submit", "restore", source, "$images/restored-" + UUID.randomUUID())
    }
    if (creating) AlertDialog(
        { creating = false },
        title = { Text(stringResource(R.string.vm_create_source_title)) },
        text = {
            Column {
                listOf(
                    "disk" to stringResource(R.string.vm_source_disk),
                    "iso" to stringResource(R.string.vm_source_iso),
                    "kernel" to stringResource(R.string.vm_source_kernel),
                    "blank" to stringResource(R.string.vm_source_blank),
                ).forEach { (key, label) ->
                    Line(label, click = { new(key) }) { Icon(painterResource(R.drawable.arrow_forward), null) }
                }
                Line(stringResource(R.string.vm_source_restore), click = { creating = false; restoring = true })
                ImagePicker(json = true) { new("json:" + it) }
            }
        },
        confirmButton = { TextButton({ creating = false }) { Text(stringResource(R.string.action_cancel)) } }
    )
    confirm?.let { (title, f) ->
        AlertDialog(
            { confirm = null },
            title = { Text(title) },
            confirmButton = { TextButton({ confirm = null; f() }) { Text(stringResource(R.string.action_confirm)) } },
            dismissButton = { TextButton({ confirm = null }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }
    if (result.isNotEmpty()) AlertDialog(
        { result = ""; resultTitle = "" },
        title = { Text(resultTitle.ifBlank { stringResource(R.string.dialog_details_title) }) },
        text = {
            val summary = remember(result, context) { describeResult(context, result) }
            var raw by remember(result) { mutableStateOf(false) }
            Column {
                if (summary != null) TextButton({ raw = !raw }) {
                    Text(stringResource(if (raw) R.string.dialog_back_summary else R.string.dialog_view_raw))
                }
                SelectionContainer {
                    Text(
                        if (raw || summary == null) result else summary,
                        Modifier.verticalScroll(rememberScrollState()),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        },
        confirmButton = { TextButton({ result = ""; resultTitle = "" }) { Text(stringResource(R.string.action_close)) } }
    )
}

@Composable
private fun LanguageCard() {
    val ctx = LocalContext.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    val current = remember(ctx) { LocaleHelper.current(ctx) }
    val currentLabel = if (current == AppLanguage.System) stringResource(R.string.lang_follow_system) else current.nativeName
    Caption(stringResource(R.string.lang_section))
    Panel {
        Line(
            title = stringResource(R.string.lang_title),
            note = stringResource(R.string.lang_desc),
            click = { expanded = !expanded }
        ) {
            Text(currentLabel, color = MaterialTheme.colorScheme.primary)
            Icon(painterResource(R.drawable.expand_more), null)
        }
        if (expanded) {
            AppLanguage.entries.forEach { lang ->
                val label = if (lang == AppLanguage.System) stringResource(R.string.lang_follow_system) else lang.nativeName
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            expanded = false
                            LocaleHelper.apply(ctx, lang)
                        },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(current == lang, {
                        expanded = false
                        LocaleHelper.apply(ctx, lang)
                    })
                    Text(label)
                }
            }
        }
    }
}

internal fun QemuGzvmConfig.media() = ((if (disk) diskPaths else emptyList()) + (if (cdrom) isoPaths else emptyList())).filter(String::isNotBlank)

private fun describeResult(ctx: Context, text: String): String? {
    if (runCatching { UUID.fromString(text) }.isSuccess) return ctx.getString(R.string.res_task_submitted)
    if (text.startsWith("imported ")) return ctx.getString(R.string.res_module_imported)
    if (text == "module in use") return ctx.getString(R.string.res_module_in_use)
    if (text == "unknown loaded module") return ctx.getString(R.string.res_module_unknown)
    if (text == "missing or invalid module") return ctx.getString(R.string.res_module_missing)
    if (text == "unload failed") return ctx.getString(R.string.res_module_unload_failed)
    if (text.contains("system restored")) return ctx.getString(R.string.res_module_restored)
    if (text == "invalid module") return ctx.getString(R.string.res_module_invalid)
    if (text == "unapproved module digest") return ctx.getString(R.string.res_module_bad_digest)
    if (text == "unsupported kernel or system module") return ctx.getString(R.string.res_module_unsupported)
    if ("policy=" in text && "source=" in text) return moduleSummary(text, ctx)
    if (text.startsWith("[")) {
        val rows = runCatching { org.json.JSONArray(text) }.getOrNull() ?: return null
        if (rows.length() == 0) return ctx.getString(R.string.res_no_records)
        if (rows.optJSONObject(0)?.has("mode") != true) return null
        return buildString {
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                appendLine(networkName(row.optString("mode"), ctx))
                val ports = row.getJSONArray("ports")
                for (j in 0 until ports.length()) {
                    val port = ports.getJSONObject(j)
                    append(port.optString("device"))
                    append("  " + ctx.getString(if (port.isNull("profile")) R.string.res_port_idle else R.string.res_port_connected))
                    if (!port.isNull("subnet")) append("  " + port.optString("subnet"))
                    appendLine()
                }
                appendLine()
            }
        }.trim()
    }
    if (!text.startsWith("{")) return null
    val obj = runCatching { org.json.JSONObject(text) }.getOrNull() ?: return null
    obj.optJSONArray("instances")?.let { list ->
        return if (list.length() == 0) ctx.getString(R.string.res_no_running_vms)
        else (0 until list.length()).joinToString("\n") { i ->
            val vm = list.getJSONObject(i)
            ctx.getString(R.string.res_instance_pid, vm.optInt("slot") + 1, vm.optInt("pid"))
        }
    }
    val state = when (obj.optString("state")) {
        "Stopped" -> ctx.getString(R.string.vm_status_stopped)
        "Starting" -> ctx.getString(R.string.vm_status_starting)
        "Running" -> ctx.getString(R.string.vm_status_running)
        "Failed" -> ctx.getString(R.string.vm_status_failed)
        else -> return null
    }
    return buildString {
        appendLine(ctx.getString(R.string.res_instance_state, obj.optInt("slot") + 1, state))
        if (obj.optInt("pid") > 0) appendLine(ctx.getString(R.string.res_pid_line, obj.optInt("pid")))
        if (obj.has("rssPages")) {
            appendLine(ctx.getString(R.string.res_rss_line, obj.optLong("rssPages") * obj.optLong("pageBytes") / 1048576))
            appendLine(ctx.getString(R.string.res_cpu_time_line, obj.optLong("cpuTicks") / obj.optLong("ticksPerSecond").coerceAtLeast(1)))
        }
        obj.optJSONArray("ports")?.let { ports ->
            for (i in 0 until ports.length()) {
                val port = ports.getJSONObject(i)
                appendLine()
                appendLine(port.optString("tap") + "   ·   " + networkName(port.optString("mode"), ctx))
                appendLine(ctx.getString(R.string.res_rx_tx_kib, port.optLong("rx_bytes") / 1024, port.optLong("tx_bytes") / 1024))
            }
        }
    }.trim()
}

@Composable
internal fun SlowProgress(modifier: Modifier = Modifier.fillMaxWidth()) {
    val visible by produceState(false) { delay(1000); value = true }
    if (visible) LinearProgressIndicator(modifier)
}
