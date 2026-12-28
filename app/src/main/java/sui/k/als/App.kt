package sui.k.als

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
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
private val icons = listOf(R.drawable.lu_server, R.drawable.lu_hard_drive, R.drawable.lu_network, R.drawable.lu_activity, R.drawable.lu_sliders_horizontal)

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
    val library by produceState(VmLibrary(), revision) {
        value = withContext(Dispatchers.IO) { vmLibrary(context) }
    }
    val machines = library.machines
    var once by remember { mutableStateOf<Pair<String, QemuGzvmConfig>?>(null) }
    once?.let { (id, c) -> OnceDialog(id, c, { once = null }, onStart) }
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var snapshotPath by rememberSaveable { mutableStateOf("") }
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
    fun inspect(vararg args: String) {
        if (ManagerService.status.value != ManagerService.Status.Ready) {
            result = context.getString(R.string.daemon_start_first)
            return
        }
        run { tool(*args) }
    }
    fun shutdown(id: String) {
        val worker = VMRuntime.find(id) ?: return
        val runId = worker.currentLaunch?.runId ?: return
        val name = machines.find { it.first.id == id }?.second?.name ?: id
        confirm = "$name · " + context.getString(R.string.ses_power_confirm_sd) to {
            if (worker.state == VMRunState.Running && worker.currentLaunch?.runId == runId) inspect("shutdown", id)
        }
    }
    fun stopManager() {
        confirm = context.getString(R.string.daemon_stop_confirm) to { ManagerService.stop(context) }
    }
    fun new(source: String) {
        creating = false
        context.startActivity(
            android.content.Intent(context, MainActivity::class.java)
                .putExtra("destination", Destination.Gzvm.name)
                .putExtra("profile", UUID.randomUUID().toString())
                .putExtra("source", source)
        )
    }
    val service by ManagerService.status.collectAsState()
    LaunchedEffect(service) {
        if (service == ManagerService.Status.Stopped || service == ManagerService.Status.Disconnected) tab = tabRes.lastIndex
        val intent = (context as? android.app.Activity)?.intent
        if (service == ManagerService.Status.Ready && intent?.getBooleanExtra("confirmManagerStop", false) == true) {
            intent.removeExtra("confirmManagerStop")
            tab = tabRes.lastIndex
            stopManager()
        }
    }
    BackHandler(active || tab != 0) {
        if (tab != 0) tab = 0 else (context as android.app.Activity).moveTaskToBack(true)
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
                    { snapshotPath = ""; tab = i },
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
                        onClick = { snapshotPath = ""; tab = i },
                        icon = { Icon(painterResource(icons[i]), null) },
                        label = { Text(t) }
                    )
                }
            }
            Box(Modifier.weight(1f)) {
                val page = tab
                states.SaveableStateProvider(page) {
                    if (page == 2) Networks(library, ::shutdown) else if (page == 3) Monitor(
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
                    } else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 20.dp, 16.dp, 24.dp)) {
                        if (page == 0 || page == 4) item {
                            PageTitle(tabs[page]) {
                                if (page == 0 && gz) NewButton { creating = true }
                                if (page == 4) IconButton({ reload++ }) {
                                    Icon(painterResource(R.drawable.refresh_vm), stringResource(R.string.action_refresh))
                                }
                            }
                            if (working) SlowProgress()
                        }
                        when (page) {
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
                                    val transitioning = w?.state == VMRunState.Starting || w?.state == VMRunState.Stopping
                                    val status = when (w?.state) {
                                        VMRunState.Starting -> stringResource(R.string.vm_status_starting)
                                        VMRunState.Running -> stringResource(R.string.vm_status_running)
                                        VMRunState.Stopping -> stringResource(R.string.vm_status_stopping)
                                        VMRunState.Failed -> stringResource(R.string.vm_status_failed)
                                        else -> stringResource(if (ready) R.string.vm_status_stopped else R.string.vm_status_unconfigured)
                                    }
                                    val open = { if (running) { VMRuntime.select(w); onDisplay() } else if (c != null) onEdit(p.id) }
                                    Machine(c?.name ?: stringResource(R.string.vm_config_read_error), status, c, library.networks[c?.networkId], files, running, failed || c == null, transitioning, open,
                                        shortcuts = {
                                            Shortcut(R.drawable.lu_scroll_text, R.string.mon_tab_logs) { states.removeState(3); monitorId = p.id; monitorSection = 1; tab = 3 }
                                            if (w?.state == VMRunState.Running) {
                                                Shortcut(R.drawable.lu_power, R.string.vm_menu_shutdown) { shutdown(p.id) }
                                            }
                                            if (running && c?.serial == true) {
                                                Shortcut(R.drawable.lu_terminal, R.string.vm_menu_serial) { VMRuntime.select(w); onConsole() }
                                            } else if (!active && c?.disk == true) {
                                                c.diskPaths.firstOrNull { it.isNotBlank() }?.let { path ->
                                                    Shortcut(R.drawable.lu_camera, R.string.disk_subtab_snapshots) { states.removeState(1); snapshotPath = path; tab = 1 }
                                                }
                                            }
                                        }) {
                                        Box {
                                            val colors = ButtonDefaults.buttonColors()
                                            SplitButtonLayout(
                                                leadingButton = {
                                                    SplitButtonDefaults.LeadingButton(
                                                        onClick = { if (running || !ready) open() else onStart(c, p.id) },
                                                        enabled = c != null && !transitioning && (running || !ready || live < 2),
                                                        colors = colors, modifier = Modifier.heightIn(min = 48.dp),
                                                        contentPadding = PaddingValues(horizontal = 14.dp)
                                                    ) {
                                                        Icon(painterResource(if (running) R.drawable.lu_monitor else if (ready) R.drawable.lu_play else R.drawable.lu_sliders_horizontal),
                                                            null, Modifier.size(18.dp))
                                                        Spacer(Modifier.width(6.dp))
                                                        Text(stringResource(if (running) R.string.vm_btn_open else if (ready) R.string.vm_btn_start else R.string.vm_btn_configure),
                                                            fontWeight = FontWeight.Bold)
                                                    }
                                                },
                                                trailingButton = {
                                                    SplitButtonDefaults.TrailingButton(
                                                        checked = menu, onCheckedChange = { menu = it }, colors = colors,
                                                        modifier = Modifier.size(48.dp)
                                                    ) {
                                                        Icon(painterResource(R.drawable.lu_ellipsis), stringResource(R.string.vm_more))
                                                    }
                                                }
                                            )
                                            DropdownMenu(menu, { menu = false }) {
                                                fun close() { menu = false }
                                                @Composable fun option(label: String, f: () -> Unit) {
                                                    DropdownMenuItem({ Text(label) }, { close(); f() })
                                                }
                                                if (running) {
                                                    if (c?.serial == true) option(stringResource(R.string.vm_menu_serial)) { VMRuntime.select(w); onConsole() }
                                                    option(stringResource(R.string.vm_menu_perf)) { monitorId = p.id; monitorSection = 0; tab = 3 }
                                                    option(stringResource(R.string.vm_menu_shutdown)) { shutdown(p.id) }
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
                                    }
                                }
                            }
                            1 -> item { DiskShelf(machines, active, snapshotPath) { diskSource = it; disks = true } }
                            4 -> item {
                                val liveWorkers = VMRuntime.workers.filter { it.busy }
                                DaemonStatusCard(
                                    liveWorkers = liveWorkers,
                                    onStopManager = ::stopManager,
                                    onStartManager = {
                                        ManagerService.start(context)
                                        reload++
                                    }
                                )
                                val module by produceState("", reload, live, service) {
                                    if (service != ManagerService.Status.Ready) return@produceState
                                    value = withContext(Dispatchers.IO) { runCatching { tool("module", "status") }.getOrElse { it.toString() } }
                                }
                                if (gz && service == ManagerService.Status.Ready && module.isBlank()) SlowProgress() else if (gz && service == ManagerService.Status.Ready) Driver(
                                    module,
                                    !active,
                                    { resultTitle = ""; result = module },
                                    { k -> confirm = context.getString(R.string.manage_driver_switch_confirm) to { inspect("module", k) } }
                                ) { path -> inspect("module", "import", path) }

                                Panel { LanguageRow() }
                                if (gz && "gunyah" in backends) TextButton(onQemuGunyah) { Text("Gunyah") }
                            }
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
                Line(stringResource(R.string.vm_source_restore), click = { creating = false; restoring = true }) { Icon(painterResource(R.drawable.arrow_forward), null) }
                ImagePicker(json = true, trigger = { open ->
                    Line(stringResource(R.string.import_vm), click = open) { Icon(painterResource(R.drawable.arrow_forward), null) }
                }) { new("json:" + it) }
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
private fun LanguageRow() {
    val ctx = LocalContext.current
    val current = remember(ctx) { LocaleHelper.current(ctx) }
    val currentLabel = if (current == AppLanguage.System) stringResource(R.string.lang_follow_system) else current.nativeName
    DisclosureRow(R.drawable.lu_languages, stringResource(R.string.lang_title), currentLabel) { close ->
        AppLanguage.entries.forEach { lang ->
            val label = if (lang == AppLanguage.System) stringResource(R.string.lang_follow_system) else lang.nativeName
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable {
                        close()
                        LocaleHelper.apply(ctx, lang)
                    },
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(current == lang, {
                    close()
                    LocaleHelper.apply(ctx, lang)
                })
                Text(label)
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
