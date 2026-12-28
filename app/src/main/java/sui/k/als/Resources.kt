package sui.k.als

import androidx.compose.animation.AnimatedVisibility
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import androidx.compose.foundation.lazy.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.channels.Channel
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import org.json.*
import sui.k.als.qemu.gzvm.*
import sui.k.als.qemu.vm.*
import sui.k.als.ui.*
import java.io.File

private val modes = listOf("nat", "host", "isolated")

private fun modeShortLabel(ctx: Context, mode: String) = when (mode) {
    "nat" -> ctx.getString(R.string.net_mode_nat_short)
    "host" -> ctx.getString(R.string.net_mode_host_short)
    else -> ctx.getString(R.string.net_mode_isolated_short)
}

private fun transportName(ctx: Context, t: HostTransport) = when (t) {
    HostTransport.None -> ctx.getString(R.string.net_transport_none)
    HostTransport.Vpn -> ctx.getString(R.string.net_transport_vpn)
    HostTransport.Ethernet -> ctx.getString(R.string.net_transport_eth)
    HostTransport.Wifi -> ctx.getString(R.string.net_transport_wifi)
    HostTransport.Cellular -> ctx.getString(R.string.net_transport_cell)
    HostTransport.Other -> ctx.getString(R.string.net_transport_other)
}

private fun modeIcon(mode: String) = when (mode) {
    "nat" -> R.drawable.globe_vm
    "host" -> R.drawable.topology
    else -> R.drawable.lock_vm
}

private fun copyText(ctx: Context, label: String, text: String) {
    ctx.getSystemService(ClipboardManager::class.java)
        ?.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(ctx, ctx.getString(R.string.action_copied, text), Toast.LENGTH_SHORT).show()
}

@Composable
internal fun NetworkFields(cfg: QemuGzvmConfig, change: (QemuGzvmConfig) -> Unit) {
    val ctx = LocalContext.current
    val rev by profileRevision.collectAsState()
    val loaded by produceState<Result<List<NetworkProfile>>?>(null, rev) {
        value = withContext(Dispatchers.IO) { runCatching { NetworkProfiles.read(ctx) } }
    }
    val result = loaded ?: return SlowProgress()
    val choices = result.getOrNull()
    if (choices == null) {
        Text(stringResource(R.string.link_changed), color = MaterialTheme.colorScheme.error)
        return
    }
    if (choices.isEmpty()) {
        LaunchedEffect(cfg.network, cfg.networkId) {
            if (cfg.network || cfg.networkId.isNotEmpty()) change(NetworkProfiles.disconnected(cfg))
        }
        Text(stringResource(R.string.links_empty))
        return
    }
    val current = choices.find { it.id == cfg.networkId }
    val fallback = choices.firstOrNull { it.id == DEFAULT_LINK } ?: choices.first()
    ALSSwitchRow(stringResource(R.string.ed_net_enable), checked = cfg.network) { enabled ->
        change(if (enabled) (current ?: fallback).bind(cfg.copy(network = true)) else cfg.copy(network = false))
    }
    if (!cfg.network) return
    LaunchedEffect(choices, cfg.networkId) {
        if (cfg.networkId.isNotEmpty() && current == null) change(NetworkProfiles.disconnected(cfg))
    }
    fun label(n: NetworkProfile) = n.name + "  ·  " + n.subnet + ".0/24"
    ALSChoiceField(stringResource(R.string.link_network),
        current?.let(::label) ?: stringResource(R.string.link_legacy), choices.map(::label)) { value ->
        val n = choices.first { label(it) == value }
        change(n.bind(cfg.copy(tcpForwards = emptyMap())))
    }
}

@Composable
private fun ForwardFields(ports: String, setPorts: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = scheme.outlineVariant)
    val rows = if (ports.isBlank()) emptyList() else ports.split(",").filter { it.isNotBlank() }
    val usedHostPorts = rows.mapNotNull { it.substringBefore(":").trim().toIntOrNull() }.toSet()
    val has22 = rows.any { it.substringAfter(":", "").trim() == "22" }
    val has80 = rows.any { it.substringAfter(":", "").trim() == "80" }
    Caption(stringResource(R.string.net_editor_fwd_title))
    rows.forEachIndexed { i, pair ->
        val h = pair.substringBefore(":")
        val g = pair.substringAfter(":", "")
        fun update(v: String) {
            setPorts(rows.toMutableList().apply { set(i, v) }.joinToString(","))
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ALSTextField(stringResource(R.string.net_editor_fwd_host), h, Modifier.weight(1f), numeric = true) { update("$it:$g") }
            Text("→")
            ALSTextField(stringResource(R.string.net_editor_fwd_guest), g, Modifier.weight(1f), numeric = true) { update("$h:$it") }
            IconButton({ setPorts(rows.filterIndexed { j, _ -> i != j }.joinToString(",")) }) {
                Icon(painterResource(R.drawable.delete), stringResource(R.string.net_editor_fwd_delete))
            }
        }
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton({ setPorts((rows + ":").joinToString(",")) }) { Text(stringResource(R.string.net_editor_fwd_add)) }
        if (!has22) {
            val ssh = (2222..2299).firstOrNull { it !in usedHostPorts }
            TextButton({ setPorts((rows + "$ssh:22").joinToString(",")) }, enabled = ssh != null) { Text("＋ SSH") }
        }
        if (!has80) {
            val http = (8080..8099).firstOrNull { it !in usedHostPorts }
            TextButton({ setPorts((rows + "$http:80").joinToString(",")) }, enabled = http != null) { Text("＋ HTTP") }
        }
    }
}

@Composable
private fun NetworkOptions(cfg: QemuGzvmConfig, change: (QemuGzvmConfig) -> Unit, mtu: String, setMtu: (String) -> Unit) {
    val ctx = LocalContext.current
    val primary = cfg.networks.first()
    val extras = cfg.networks.drop(1)
    val labels = remember(ctx) { modes.map { modeShortLabel(ctx, it) } }

    Caption(stringResource(R.string.net_editor_primary))
    Strip(labels, modes.indexOf(primary).coerceAtLeast(0)) { idx ->
        val chosen = modes[idx]
        if (chosen != primary) {
            val next = listOf(chosen) + extras.filterNot { it == chosen }
            change(cfg.copy(networks = next))
        }
    }

    val availableExtras = modes.filterNot { it in cfg.networks }
    if (extras.isNotEmpty() || availableExtras.isNotEmpty()) {
        Caption(stringResource(R.string.net_editor_extra_nics))
        extras.forEachIndexed { idx, mode ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Glyph(modeIcon(mode))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.net_editor_nic_n, idx + 2, networkName(mode, ctx)), fontWeight = FontWeight.SemiBold)
                }
                TextButton({ change(cfg.copy(networks = cfg.networks - mode)) }) { Text(stringResource(R.string.action_remove)) }
            }
        }
        if (availableExtras.isNotEmpty()) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                availableExtras.forEach { mode ->
                    TextButton({ change(cfg.copy(networks = cfg.networks + mode)) }) {
                        Text(stringResource(R.string.net_editor_add_nic, modeShortLabel(ctx, mode)))
                    }
                }
            }
        }
    }

    ALSTextField(
        stringResource(R.string.net_editor_mtu),
        mtu,
        numeric = true
    ) { setMtu(it) }

}

private val NetworkProfile.onSwitch: Boolean
    get() = userSwitch && modes == listOf("nat")

private val NetworkUplink.label get() = when (this) {
    NetworkUplink.AUTO -> R.string.net_uplink_auto
    NetworkUplink.VPN -> R.string.net_uplink_vpn
    NetworkUplink.DIRECT -> R.string.net_uplink_direct
}

@Composable
private fun NetworkRow(n: NetworkProfile, count: Int, edit: () -> Unit, remove: () -> Unit) {
    val ctx = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    Surface(onClick = edit, color = colors.surfaceContainerLow, shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(n.name, Modifier.weight(1f), style = type.titleLarge, fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.link_count, count), style = type.labelMedium, color = colors.onSurfaceVariant)
                IconButton(onClick = remove) {
                    Icon(painterResource(R.drawable.lu_trash_2), stringResource(R.string.link_delete_title, n.name),
                        Modifier.size(20.dp), tint = colors.error)
                }
                IconButton(onClick = edit) {
                    Icon(painterResource(R.drawable.lu_chevron_right), stringResource(R.string.link_edit), Modifier.size(18.dp))
                }
            }
            val ranges = n.ranges
            n.modes.forEachIndexed { i, mode ->
                Row(Modifier.padding(top = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (mode == "isolated") "—" else ranges[i] + ".0/24",
                        Modifier.weight(1f), style = type.titleMedium, fontFamily = FontFamily.Monospace, color = colors.primary)
                    val label = modeShortLabel(ctx, mode)
                    Text(if (mode == "nat") "$label  ·  " + stringResource(n.uplink.label) else label,
                        style = type.labelMedium)
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 10.dp), color = colors.outlineVariant)
            @Composable fun field(label: String, value: String, modifier: Modifier = Modifier) {
                Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(label, style = type.labelMedium, color = colors.onSurfaceVariant)
                    Text(value, style = type.bodyMedium, fontFamily = FontFamily.Monospace)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (n.modes.any { it != "isolated" }) field("DHCP", ".${n.start}–.${n.end}", Modifier.weight(1.35f))
                if ("nat" in n.modes) field("DNS", n.dns.ifBlank { stringResource(R.string.net_dns_auto) }, Modifier.weight(1.4f))
                field(if (n.onSwitch) "gVisor · MTU" else "TAP · MTU", n.mtu.toString())
            }
            if (!n.forwards.isNullOrEmpty() && n.modes.first() == "nat") {
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("TCP", color = colors.onSurfaceVariant, style = type.labelMedium)
                    Text(n.forwards.entries.joinToString("   ") { "${it.key} → ${it.value}" },
                        fontFamily = FontFamily.Monospace, style = type.bodyMedium)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NetworkEditor(library: VmLibrary, id: String, remove: (NetworkProfile) -> Unit, dismiss: () -> Unit) {
    val ctx = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val saved = library.links ?: return
    var error by remember { mutableStateOf("") }
    var writing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun commit(action: () -> Unit) {
        if (writing) return
        writing = true
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching(action) }
            writing = false
            result.onSuccess { dismiss() }.onFailure { error = it.toString() }
        }
    }
    val old = saved.getOrNull()?.find { it.id == id }
    var uplink by rememberSaveable(id) { mutableStateOf(old?.uplink ?: NetworkUplink.AUTO) }
    var userMode by rememberSaveable(id) { mutableStateOf(old?.onSwitch ?: true) }
    var name by rememberSaveable(id) { mutableStateOf(old?.name.orEmpty()) }
    var mtu by rememberSaveable(id) { mutableStateOf((old?.mtu ?: 1500).toString()) }
    var selected by rememberSaveable(id) { mutableStateOf(old?.modes ?: listOf("nat")) }
    var subnet by rememberSaveable(id) { mutableStateOf(old?.subnet ?: NetworkProfiles.available(saved.getOrNull().orEmpty())) }
    var first by rememberSaveable(id) { mutableStateOf((old?.start ?: 10).toString()) }
    var last by rememberSaveable(id) { mutableStateOf((old?.end ?: 200).toString()) }
    var dns by rememberSaveable(id) { mutableStateOf(old?.dns.orEmpty()) }
    var ports by rememberSaveable(id) { mutableStateOf(old?.forwards.orEmpty().entries.joinToString(",") { "${it.key}:${it.value}" }) }
    val activeModes = if (userMode) listOf("nat") else selected
    val base = AppConfig.normalizeSubnetBase(subnet)
    val ranges = activeModes.indices.map { shiftedPrefix(base, it) }
    val routes = if (activeModes.first() != "nat" || ports.isBlank()) emptyList() else ports.split(",")
    val mapped = routes.mapNotNull {
        val h = it.substringBefore(":").toIntOrNull()
        val g = it.substringAfter(":", "").toIntOrNull()
        if (h != null && g != null && h in 1024..65535 && g in 1..65535) h to g else null
    }.toMap()
    val warning = when {
        !AppConfig.isValidSubnetBase(subnet) -> R.string.net_subnet_invalid
        saved.getOrNull().orEmpty().any { it.id != id && it.ranges.any(ranges::contains) } -> R.string.link_overlap
        first.toIntOrNull() !in 2..250 || last.toIntOrNull() !in first.toInt()..254 -> R.string.net_dhcp_invalid
        !validDns(dns) || AppConfig.parseDnsList(dns).any { it == "${ranges.getOrNull(activeModes.indexOf("nat"))}.1" } -> R.string.link_dns_error
        mapped.size != routes.size -> R.string.link_port_error
        mtu.toIntOrNull() !in 1280..1500 -> R.string.ed_err_mtu_range
        else -> 0
    }
    val valid = warning == 0 && name.isNotBlank() && name.trim().length <= 48 && mtu.toIntOrNull() in 1280..1500 &&
        saved.getOrNull()?.none { it.id != id && it.name.equals(name.trim(), true) } == true &&
        modes.none { networkName(it, ctx).equals(name.trim(), true) }
    fun close() { if (!writing) dismiss() }
    ModalBottomSheet(onDismissRequest = ::close, sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = colors.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 18.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(if (old == null) R.string.link_create else R.string.link_edit),
                    Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                TextButton(::close) { Text(stringResource(R.string.action_cancel)) }
                Button({
                    val network = NetworkProfile(id, name.trim(), activeModes, mtu.toInt(),
                        base, first.toInt(), last.toInt(), dns.trim(), mapped, userMode, uplink)
                    commit { NetworkProfiles.save(ctx, network) }
                }, enabled = valid && !writing, shape = RoundedCornerShape(8.dp)) { Text(stringResource(R.string.action_save)) }
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(vertical = 12.dp)) {
                ALSTextField(stringResource(R.string.link_name), name) { name = it }
                Spacer(Modifier.height(8.dp))
                Strip(listOf(stringResource(R.string.switch_label), stringResource(R.string.tap_label)), if (userMode) 0 else 1) { userMode = it == 0 }
                AnimatedVisibility(!userMode) {
                    Column { NetworkOptions(QemuGzvmConfig(networks = selected), { selected = it.networks }, mtu) { mtu = it } }
                }
                if ("nat" in activeModes) {
                    Text(stringResource(R.string.net_uplink), style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant)
                    Strip(NetworkUplink.entries.map { stringResource(it.label) }, uplink.ordinal) {
                        uplink = NetworkUplink.entries[it]
                    }
                }
                ALSTextField(stringResource(R.string.net_subnet_label), subnet) { subnet = it }
                if (warning != R.string.net_subnet_invalid) activeModes.forEachIndexed { i, mode ->
                    if (mode != "isolated") Text(modeShortLabel(ctx, mode) + "  " + ranges[i] + ".1/24", fontFamily = FontFamily.Monospace)
                }
                if (activeModes.any { it != "isolated" }) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ALSTextField(stringResource(R.string.net_dhcp_start), first, Modifier.weight(1f), numeric = true) { first = it }
                        ALSTextField(stringResource(R.string.net_dhcp_end), last, Modifier.weight(1f), numeric = true) { last = it }
                    }
                }
                if ("nat" in activeModes) ALSTextField(stringResource(R.string.net_custom_dns), dns) { dns = it }
                if (userMode) ALSTextField(stringResource(R.string.net_editor_mtu), mtu, numeric = true) { mtu = it }
                if (activeModes.first() == "nat") ForwardFields(ports) { ports = it }
                if (!userMode && "nat" in activeModes) Text(stringResource(R.string.tap_hint), color = colors.primary, style = MaterialTheme.typography.labelMedium)
                if (userMode && ports.isNotBlank()) Text(stringResource(R.string.switch_ports), color = colors.primary, style = MaterialTheme.typography.labelMedium)
                if (warning != 0) Text(stringResource(warning), color = MaterialTheme.colorScheme.error)
                if (old != null) {
                    TextButton({ remove(old) }, enabled = !writing) { Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error) }
                }
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
internal fun Networks(library: VmLibrary, shutdown: (String) -> Unit) {
    val saved = library.links
    val links = saved?.getOrNull().orEmpty()
    val counts = remember(library) { library.machines.filter { it.second?.network == true }.groupingBy { it.second?.networkId }.eachCount() }
    var deleting by remember { mutableStateOf<NetworkProfile?>(null) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    val launches = VMRuntime.workers.filter { it.busy }.mapNotNull { w ->
        w.currentLaunch?.takeIf { it.backend == VMBackend.Gzvm }?.let { w.slot to it.configuration }
    }
    val runtime = remember(launches) {
        launches.map { (slot, json) -> slot to parseQemuGzvmConfigJson(json) }.filter { it.second.network }
    }
    val ctx = LocalContext.current
    val revision by AppSettings.revision.collectAsState()
    val settings by produceState<AppConfig?>(null, revision, refresh, runtime.isNotEmpty()) {
        if (runtime.isNotEmpty()) value = withContext(Dispatchers.IO) { AppSettings.load(ctx) }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 16.dp, 16.dp, 24.dp)) {
        item("uplink") {
            HostActions(refresh, { refresh++ }) {
                NewButton(enabled = saved?.isSuccess == true) { editing = java.util.UUID.randomUUID().toString() }
            }
            saved?.exceptionOrNull()?.let { Text(it.toString(), color = MaterialTheme.colorScheme.error) }
            if (saved == null) SlowProgress()
            if (saved?.isSuccess == true && links.isEmpty()) Text(stringResource(R.string.links_empty), style = MaterialTheme.typography.bodyMedium)
        }
        items(links, key = { "net:" + it.id }, contentType = { "network" }) { n ->
            NetworkRow(n, counts[n.id] ?: 0, edit = { editing = n.id }, remove = { deleting = n })
        }
        if (runtime.isNotEmpty()) item("leases") {
            settings?.let { ActiveNetworks(runtime, it, refresh, shutdown) }
        }
    }
    editing?.let { NetworkEditor(library, it, remove = { network -> deleting = network }) { editing = null } }
    deleting?.let { target ->
        val active = runtime.mapNotNull { (_, cfg) -> cfg.name.takeIf { cfg.networkId == target.id } }
        val attached = library.machines.mapNotNull { (profile, cfg) ->
            if (cfg?.networkId == target.id) profile.id to cfg.name else null
        }.toMap()
        var writing by remember(target) { mutableStateOf(false) }
        var error by remember(target) { mutableStateOf("") }
        val scope = rememberCoroutineScope()
        AlertDialog(
            onDismissRequest = { if (!writing) deleting = null },
            title = { Text(stringResource(R.string.link_delete_title, target.name)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (active.isNotEmpty()) Text(stringResource(R.string.link_delete_active, active.joinToString("\n")))
                    if (attached.isNotEmpty()) Text(stringResource(R.string.link_delete_detach, attached.values.joinToString("\n")))
                    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                    if (writing) SlowProgress()
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    writing = true
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching { NetworkProfiles.remove(ctx, target, attached.keys) }
                        }
                        writing = false
                        result.onSuccess { deleting = null; editing = null }
                            .onFailure { error = it.message ?: it.toString() }
                    }
                }, enabled = !writing) {
                    Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton({ deleting = null }, enabled = !writing) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun HostActions(refresh: Int, reload: () -> Unit, create: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val lifecycle = (ctx as androidx.activity.ComponentActivity).lifecycle
    val colors = MaterialTheme.colorScheme
    val uplink by produceState<HostUplinkSnapshot?>(null, refresh) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            withContext(Dispatchers.IO) {
                val changes = Channel<Unit>(Channel.CONFLATED)
                val cm = ctx.getSystemService(ConnectivityManager::class.java)
                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) { changes.trySend(Unit) }
                    override fun onLost(network: Network) { changes.trySend(Unit) }
                    override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) { changes.trySend(Unit) }
                }
                val registered = runCatching { cm.registerDefaultNetworkCallback(callback) }.isSuccess
                try {
                    changes.trySend(Unit)
                    for (change in changes) {
                        // Coalesce the initial available/link-properties burst outside Binder callbacks.
                        delay(80)
                        changes.tryReceive()
                        value = runCatching { HostNetworkInfo.probe(ctx, true) }.getOrNull()
                    }
                } finally {
                    if (registered) runCatching { cm.unregisterNetworkCallback(callback) }
                    changes.close()
                }
            }
        }
    }
    val u = uplink
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (u?.connected == true) colors.runningColor else colors.outline))
        Text(when {
            u == null -> stringResource(R.string.net_detecting)
            !u.connected -> stringResource(R.string.net_host_offline)
            u.usingVpn -> stringResource(R.string.net_host_connected_vpn, u.interfaceName.orEmpty())
            else -> stringResource(R.string.net_host_connected, transportName(ctx, u.transport), u.interfaceName.orEmpty())
        }, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        IconButton(reload) { Icon(painterResource(R.drawable.refresh_vm), stringResource(R.string.action_refresh)) }
        create()
    }
    if (u?.connected == true) {
        val info = buildList {
            u.hostIpv4?.let { add(ctx.getString(R.string.net_host_ip, it)) }
            u.gatewayIpv4?.let { add(ctx.getString(R.string.net_host_gw, it)) }
            if (u.dnsServers.isNotEmpty()) add(ctx.getString(R.string.net_host_dns, u.dnsServers.take(2).joinToString(", ")))
        }
        if (info.isNotEmpty()) Text(info.joinToString("  ·  "), style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant, fontFamily = FontFamily.Monospace)
    }
    Spacer(Modifier.height(16.dp))
}

@Composable
private fun ActiveNetworks(runtime: List<Pair<Int, QemuGzvmConfig>>, settings: AppConfig, refresh: Int, shutdown: (String) -> Unit) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val lifecycle = (ctx as androidx.activity.ComponentActivity).lifecycle
    val liveStates by produceState<Map<Int, LiveVmNetState>>(emptyMap(), runtime, refresh) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                value = withContext(Dispatchers.IO) {
                    runtime.mapNotNull { (slot, _) -> HostNetworkInfo.readLiveState(ctx, slot)?.let { slot to it } }.toMap()
                }
                delay(2000)
            }
        }
    }
    if (runtime.isNotEmpty()) {
        Caption(stringResource(R.string.net_section_live))
        runtime.forEach { (slot, conf) ->
            val liveState = liveStates[slot]
            var showManual by remember(slot, conf.name) { mutableStateOf(false) }
            Panel {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Glyph(R.drawable.machines)
                    Column(Modifier.weight(1f)) {
                        Text(conf.name, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Text(
                            stringResource(R.string.net_slot_meta, slot + 1, conf.networkMtu, conf.networks.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant
                        )
                    }
                    val worker = VMRuntime.workers[slot]
                    val profileId = worker.currentLaunch?.profileId
                    if (profileId != null && worker.state == VMRunState.Running) {
                        TextButton({ shutdown(profileId) }) { Text(stringResource(R.string.vm_menu_shutdown)) }
                    } else if (!conf.usesSwitch || liveState != null) {
                        Text(stringResource(R.string.net_online_badge), style = MaterialTheme.typography.labelMedium,
                            color = scheme.primary, fontWeight = FontWeight.SemiBold)
                    }
                }
                HorizontalDivider(color = scheme.outlineVariant)
                val now = System.currentTimeMillis()
                conf.networks.forEach { mode ->
                    val idx = VMNetwork.index(slot, mode)
                    val tap = if (conf.usesSwitch) "vm$idx" else "tap$idx"
                    val nic = liveState?.nics?.firstOrNull { it.device == tap }
                    val gw = nic?.gateway ?: conf.prefix(mode, idx) + ".1"
                    val lease = nic?.leases?.firstOrNull()
                    val leasedIp = lease?.ip
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            val route = if (mode != "nat") "" else {
                                val iface = liveState?.egressInterface
                                val exit = when {
                                    !iface.isNullOrBlank() -> iface
                                    liveState != null && conf.uplink != NetworkUplink.AUTO -> stringResource(R.string.net_uplink_offline)
                                    else -> stringResource(conf.uplink.label)
                                }
                                "  ·  $exit"
                            }
                            Text(
                                "${networkName(mode, ctx)}  ·  $tap$route",
                                fontWeight = FontWeight.SemiBold,
                                style = MaterialTheme.typography.bodyMedium
                            )
                            if (mode == "isolated") {
                                Text(
                                    stringResource(R.string.net_isolated_line),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onSurfaceVariant
                                )
                            } else {
                                if (lease != null) {
                                    Text(
                                        stringResource(R.string.net_lease_line, lease.ip, lease.mac),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = scheme.onSurface
                                    )
                                    val ttlMin = ((lease.expiresAtMs - now) / 60000L).coerceAtLeast(1L).toInt()
                                    Text(
                                        if (lease.hostname.isNotBlank()) stringResource(R.string.net_lease_host_ttl, lease.hostname, ttlMin)
                                        else stringResource(R.string.net_lease_ttl, ttlMin),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = scheme.onSurfaceVariant
                                    )
                                } else {
                                    Text(
                                        stringResource(R.string.net_waiting_dhcp),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = scheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    if (mode == "nat") stringResource(R.string.net_gw_dns_line, gw, if (conf.usesSwitch) conf.dnsServers.ifBlank { gw } else gw)
                                    else stringResource(R.string.net_gw_only_line, gw),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = scheme.onSurfaceVariant
                                )
                                if (nic != null) {
                                    Text(
                                        stringResource(R.string.net_traffic_line, bytes(nic.rxBytes), bytes(nic.txBytes)),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = scheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        if (leasedIp != null) {
                            TextButton({ copyText(ctx, "VM IP", leasedIp) }) { Text(stringResource(R.string.net_copy_ip)) }
                        }
                    }
                }
                if (conf.networks.firstOrNull() == "nat" && conf.tcpForwards.isNotEmpty()) {
                    HorizontalDivider(color = scheme.outlineVariant)
                    val targetIp = liveState?.nics?.firstOrNull { it.mode == "nat" }?.leases?.firstOrNull()?.ip
                        ?: conf.prefix("nat", slot) + "." + (if (conf.netPrefix.isEmpty()) settings.netDhcpStart else conf.poolStart)
                    Column(Modifier.padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        conf.tcpForwards.forEach { (h, g) ->
                            Text(
                                stringResource(R.string.net_tcp_fwd_line, h, targetIp, g),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = scheme.onSurfaceVariant
                            )
                        }
                    }
                }
                if (conf.networks.any { it != "isolated" }) {
                    val primary = conf.networks.first { it != "isolated" }
                    val primaryIdx = VMNetwork.index(slot, primary)
                    val primaryNic = liveState?.nics?.firstOrNull { it.index == primaryIdx }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton({ showManual = !showManual }) {
                            Text(stringResource(if (showManual) R.string.net_manual_hide else R.string.net_manual_show))
                        }
                    }
                    AnimatedVisibility(showManual) {
                        val ip = primaryNic?.leases?.firstOrNull()?.ip ?: conf.prefix(primary, primaryIdx) + "." + (if (conf.netPrefix.isEmpty()) settings.netDhcpStart else conf.poolStart)
                        val gw = primaryNic?.gateway ?: conf.prefix(primary, primaryIdx) + ".1"
                        val summary = stringResource(R.string.net_manual_template, ip, gw, if (conf.usesSwitch) conf.dnsServers.ifBlank { gw } else gw)
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(bottom = 10.dp)
                                .background(scheme.surfaceContainerHigh, RoundedCornerShape(12.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            SelectionContainer {
                                Text(summary, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                            }
                            TextButton({ copyText(ctx, "IP", summary) }) { Text(stringResource(R.string.net_manual_copy)) }
                        }
                    }
                }
            }
        }
    }

}

private data class MediaIndex(val paths: List<String>, val references: Set<String>)

@Composable
private fun mediaIndex(iso: Boolean, revision: Int): MediaIndex? = key(iso, revision) {
    val index by produceState<MediaIndex?>(null) {
        value = withContext(Dispatchers.IO) {
            val dir = if (iso) "$alsDir/iso" else images
            val paths = runCatching {
                rootRead("find $dir -maxdepth 1 -type f -print0")
                    .split('\u0000')
                    .filter { it.isNotBlank() && !it.contains('\n') }
                    .sorted()
            }.getOrDefault(emptyList())
            val refs = AppSettings.load().let { if (iso) it.mediaIso else it.mediaDisk }
            MediaIndex((paths + refs).distinct(), refs)
        }
    }
    index
}

@Composable
internal fun catalog(iso: Boolean): List<String> = mediaIndex(iso, 0)?.paths.orEmpty()

// One su per bounded batch. Match stat output by the full path, never by line
// number: a missing disk must not shift the identity tokens of its neighbours.
internal fun mediaStats(
    paths: List<String>,
    read: (String) -> String = ::rootRead
): Map<String, Pair<String, Long>> = buildMap {
    val batch = linkedSetOf<String>()
    val args = StringBuilder()
    fun flush() {
        if (batch.isEmpty()) return
        val raw = runCatching { read("stat -c '%d:%i:%s:%Z:%b:%n'$args || :") }.getOrDefault("")
        raw.lineSequence().forEach { line ->
            val fields = line.split(':', limit = 6)
            if (fields.size == 6 && fields[5] in batch && fields.take(5).all { it.toLongOrNull() != null }) {
                put(fields[5], fields.take(4).joinToString(":") to fields[4].toLong() * 512L)
            }
        }
        batch.clear()
        args.clear()
    }
    for (path in paths) {
        if (!path.startsWith('/') || path.any { it == '\u0000' || it == '\n' || it == '\r' }) continue
        val arg = quote(path)
        if (arg.length > 24000) continue
        if (batch.size == 64 || args.length + arg.length > 24000) flush()
        batch.add(path)
        args.append(' ').append(arg)
    }
    flush()
}

@Composable
internal fun DiskShelf(profiles: List<Pair<GzvmProfile, QemuGzvmConfig?>>, active: Boolean, snapshotPath: String = "", tools: (String) -> Unit) {
    val ctx = LocalContext.current
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var selected by rememberSaveable { mutableStateOf(snapshotPath) }
    val iso = tab == 1
    var revision by remember { mutableIntStateOf(0) }
    val kind = if (iso) "iso" else "disk"
    val index = mediaIndex(iso, revision)
    val scope = rememberCoroutineScope()
    var feedback by remember(tab) { mutableStateOf("") }
    var pathInput by rememberSaveable(tab) { mutableStateOf("") }
    var pending by remember { mutableStateOf<Pair<String, String>?>(null) }
    var deleting by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val refs = index?.references.orEmpty()
    fun register(op: String, path: String) {
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { tool("media", op, kind, path) } }.onSuccess {
                revision++; selected = ""; pathInput = ""
                feedback = ctx.getString(if (op == "add") R.string.disk_ref_added_msg else R.string.disk_ref_removed_msg)
            }.onFailure { feedback = it.message.orEmpty() }
        }
    }
    val owners = remember(profiles, iso) {
        profiles.flatMap { (_, c) ->
            if (c == null) emptyList()
            else (if (iso) c.isoPaths else c.diskPaths).filter { it.isNotBlank() }.map { it to c.name }
        }.groupBy({ it.first }, { it.second })
    }
    val paths = remember(index, owners) { index?.let { (it.paths + owners.keys).distinct() }.orEmpty() }
    val stats by key(iso, revision, paths) {
        produceState(emptyMap<String, Pair<String, Long>>()) {
            value = withContext(Dispatchers.IO) { mediaStats(paths) }
        }
    }
    val sizes = remember(stats) { stats.mapValues { it.value.second } }
    fun managed(path: String) = File(path).parent == (if (iso) "$alsDir/iso" else images) && !File(path).name.startsWith(".")
    fun used(path: String) = owners[path].orEmpty().isNotEmpty()
    @Composable fun deleteButton(path: String, compact: Boolean) {
        val token = stats[path]?.first
        val enabled = !deleting && token != null && !active && !used(path) && profiles.none { it.second == null }
        val click = { if (token != null) pending = path to token }
        val title = stringResource(R.string.disk_delete_file)
        if (compact) IconButton(click, enabled = enabled, colors = IconButtonDefaults.iconButtonColors(contentColor = scheme.error)) {
            Icon(painterResource(R.drawable.lu_trash_2), title, Modifier.size(20.dp))
        } else TextButton(click, enabled = enabled, colors = ButtonDefaults.textButtonColors(contentColor = scheme.error)) {
            Icon(painterResource(R.drawable.lu_trash_2), null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(title)
        }
    }
    pending?.let { (path, token) ->
        AlertDialog(onDismissRequest = { pending = null }, title = { Text(stringResource(R.string.disk_delete_file)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(path, fontFamily = FontFamily.Monospace)
                    Text(stringResource(R.string.disk_detail_actual, sizes[path]?.let(::bytes) ?: stringResource(R.string.disk_size_unknown)))
                    Text(stringResource(R.string.disk_delete_confirm))
                }
            },
            dismissButton = { TextButton({ pending = null }) { Text(stringResource(R.string.action_cancel)) } },
            confirmButton = {
                Button({
                    pending = null
                    deleting = true
                    feedback = ""
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { tool("disk", "delete", path, token) }
                            selected = ""
                            feedback = ctx.getString(R.string.disk_deleted)
                        } catch (e: Exception) {
                            feedback = ctx.getString(R.string.disk_delete_blocked, e.message.orEmpty())
                        } finally {
                            revision++
                            deleting = false
                        }
                    }
                }, enabled = !active && !used(path) && token == stats[path]?.first,
                    colors = ButtonDefaults.buttonColors(containerColor = scheme.error, contentColor = scheme.onError)) {
                    Text(stringResource(R.string.action_delete))
                }
            })
    }
    if (deleting) SlowProgress()
    if (!active && !iso && selected.isEmpty()) PendingDisks(owners) { revision++ }
    if (selected.isNotEmpty()) {
        BackHandler { selected = "" }
        PageTitle(stringResource(R.string.disk_detail_title)) { Action(stringResource(R.string.action_back)) { selected = "" } }
        Panel {
            SelectionContainer { Caption(selected) }
            Caption(stringResource(R.string.disk_detail_refs, owners[selected]?.joinToString() ?: stringResource(R.string.disk_detail_none)))
            Caption(stringResource(R.string.disk_detail_actual, sizes[selected]?.let(::bytes) ?: stringResource(R.string.disk_size_unknown)))
            if (selected in refs) TextButton({ register("remove", selected) }) { Text(stringResource(R.string.disk_ref_remove_btn)) }
            if (managed(selected) && selected !in refs) {
                deleteButton(selected, false)
                if (active || used(selected)) Text(stringResource(R.string.disk_delete_busy),
                    style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
            if (index != null && selected !in index.paths) TextButton({ register("add", selected) }) { Text(stringResource(R.string.disk_ref_add_btn)) }
            if (feedback.isNotBlank()) Caption(feedback)
            if (!active && !iso) Action(stringResource(R.string.disk_convert_branch_btn)) { tools(selected) }
        }
        if (active) { Caption(stringResource(R.string.disk_stop_vms_inspect)); return }
        var page by rememberSaveable(selected) { mutableIntStateOf(if (selected == snapshotPath) 1 else 0) }
        var version by remember(selected) { mutableIntStateOf(0) }
        if (!iso) Strip(
            listOf(
                stringResource(R.string.disk_subtab_info),
                stringResource(R.string.disk_subtab_snapshots),
                stringResource(R.string.disk_subtab_tree)
            ),
            page
        ) { page = it }
        if (page == 2) { DependencyTree(selected, paths, owners) { selected = it }; return }
        val chain by produceState("", selected, version) {
            value = withContext(Dispatchers.IO) { runCatching { tool("disk", "info", selected) }.getOrElse { it.toString() } }
        }
        if (chain.isEmpty()) SlowProgress()
        else if (page == 1 && chain.startsWith("[")) Snapshots(selected, JSONArray(chain).getJSONObject(0)) { version++; revision++ }
        else if (chain.startsWith("[")) JSONArray(chain).rows().forEachIndexed { i, node ->
            Panel {
                Caption(if (i == 0) stringResource(R.string.disk_chain_current) else stringResource(R.string.disk_chain_parent, i))
                Text(File(node.getString("filename")).name, fontWeight = FontWeight.Bold)
                Text(diskSummary(node, ctx), style = MaterialTheme.typography.bodyMedium)
            }
        } else Text(chain)
        if (!iso && page == 0 && chain.startsWith("[")) OfflineDisk(selected, JSONArray(chain))
        return
    }
    PageTitle(stringResource(R.string.disk_shelf_title)) {
        if (!active) NewButton { tools("") }
    }
    Strip(listOf(stringResource(R.string.disk_tab_virtual), stringResource(R.string.disk_tab_iso)), tab) { tab = it }
    if (feedback.isNotBlank()) Caption(feedback)
    if (index == null) SlowProgress()
    else if (paths.isEmpty()) Blank(R.drawable.lu_disc_3, stringResource(R.string.disk_empty_title))
    paths.forEach { path ->
        val file = File(path)
        val actual = sizes[path]
        val length = stats[path]?.first?.split(':')?.getOrNull(2)?.toLongOrNull()
        val unknown = stringResource(R.string.disk_size_unknown)
        val localFile = managed(path) && path !in refs
        Surface(Modifier.fillMaxWidth().padding(bottom = 10.dp), shape = RoundedCornerShape(14.dp),
            color = scheme.surfaceContainerLow) {
            Column(Modifier.clickable { selected = path; feedback = "" }.padding(horizontal = 15.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Glyph(if (iso) R.drawable.lu_disc_3 else R.drawable.lu_hard_drive)
                    Column(Modifier.weight(1f)) {
                        Text(file.name, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Glyph(R.drawable.lu_chevron_right, scheme.onSurfaceVariant)
                }
                Row(Modifier.fillMaxWidth().padding(vertical = 14.dp)) {
                    @Composable fun RowScope.amount(title: Int, n: Long?) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(title), color = scheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                            Text(n?.let(::bytes) ?: unknown, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        }
                    }
                    amount(R.string.disk_allocate, actual)
                    amount(R.string.disk_length, length)
                }
                HorizontalDivider(color = scheme.outlineVariant)
                Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Glyph(R.drawable.lu_server, scheme.onSurfaceVariant)
                    Text(owners[path]?.joinToString(" / ") ?: stringResource(R.string.disk_unused),
                        Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (localFile) deleteButton(path, true)
                    else Text(stringResource(R.string.disk_source_ext), style = MaterialTheme.typography.labelMedium, color = scheme.primary)
                }
            }
        }
    }
    Panel {
        DisclosureRow(R.drawable.lu_plus, stringResource(R.string.disk_shelf_link)) { close ->
            ALSTextField(stringResource(R.string.disk_ref_path), pathInput, path = true,
                trailing = { ImagePicker(iso, pathInput) { pathInput = it } }) { pathInput = it }
            FilledTonalButton({ register("add", pathInput); close() }, enabled = pathInput.startsWith("/")) {
                Text(stringResource(R.string.disk_ref_add_btn))
            }
        }
    }
    if (paths.size > 1) Caption(stringResource(R.string.disk_count_summary, paths.size, bytes(sizes.values.sum())) +
        if (sizes.size < paths.size) stringResource(R.string.disk_count_partial) else "")
}

@Composable
private fun DependencyTree(selected: String, paths: List<String>, owners: Map<String, List<String>>, open: (String) -> Unit) {
    val graph by produceState("", paths, selected) {
        value = withContext(Dispatchers.IO) { runCatching { tool("disk", "graph", *(paths + selected).distinct().toTypedArray()) }.getOrElse { it.toString() } }
    }
    if (graph.isEmpty()) { SlowProgress(); return }
    if (!graph.startsWith("{")) { Text(graph); return }
    val data = JSONObject(graph)
    val all = data.getJSONObject("nodes")
    val nodes = all.keys().asSequence().map { all.getJSONObject(it) }.associateBy { it.getString("path") }
    val ordered = mutableListOf<Pair<String, Int>>()
    fun visit(path: String, depth: Int) {
        ordered.add(path to depth)
        val children = nodes.getValue(path).getJSONArray("children")
        for (i in 0 until children.length()) visit(children.getString(i), depth + 1)
    }
    nodes.filterValues { !it.has("parent") }.keys.forEach { visit(it, 0) }
    ordered.forEach { (path, depth) ->
        Box(Modifier.padding(start = (depth.coerceAtMost(5) * 12).dp)) {
            Panel {
                Line(
                    (if (depth > 0) "↳ " else "") + File(path).name,
                    nodes.getValue(path).getString("format") + " · " + (owners[path]?.joinToString() ?: stringResource(R.string.disk_tree_unreferenced)),
                    { open(path) }
                )
                Caption((if (path == selected) stringResource(R.string.disk_tree_current) else "") + path)
            }
        }
    }
    val errors = data.getJSONObject("errors")
    errors.keys().forEach { Caption(it + " · " + errors.getString(it)) }
}

@Composable
private fun Snapshots(path: String, head: JSONObject, refresh: () -> Unit) {
    val ctx = LocalContext.current
    if (head.getString("format") != "qcow2") { Caption(stringResource(R.string.disk_snap_need_qcow2)); return }
    var name by remember { mutableStateOf("") }
    var remove by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun runOp(op: String, key: String) {
        busy = true
        scope.launch {
            message = withContext(Dispatchers.IO) {
                runCatching {
                    if (op == "extract") tool("tasks", "submit", "disk", op, path, key, "$images/recovered-${System.currentTimeMillis()}.qcow2")
                        .let { ctx.getString(R.string.disk_snap_extract_submitted) }
                    else { tool("disk", op, path, key); ctx.getString(R.string.action_done) }
                }.getOrElse { it.message.orEmpty() }
            }
            busy = false
            refresh()
        }
    }
    Panel {
        Caption(stringResource(R.string.disk_snap_caption))
        ALSTextField(stringResource(R.string.disk_snap_name), name) { name = it }
        TextButton({ runOp("snapshot", name) }, enabled = !busy && name.isNotBlank()) { Text(stringResource(R.string.disk_snap_create)) }
        if (busy) SlowProgress()
        if (message.isNotEmpty()) Caption(message)
    }
    val entries = head.optJSONArray("snapshots")?.rows().orEmpty()
    if (entries.isEmpty()) Caption(stringResource(R.string.disk_snap_none))
    entries.reversed().forEach { entry ->
        val key = entry.getString("name")
        Panel {
            Text(key, fontWeight = FontWeight.Bold)
            Caption(java.util.Date(entry.optLong("date-sec") * 1000).toString())
            Row {
                TextButton({ runOp("extract", key) }, enabled = !busy) { Text(stringResource(R.string.disk_snap_extract)) }
                TextButton({ remove = key }, enabled = !busy) { Text(stringResource(R.string.action_delete)) }
            }
        }
    }
    if (remove.isNotEmpty()) AlertDialog(
        { remove = "" },
        title = { Text(stringResource(R.string.disk_snap_delete_title, remove)) },
        text = { Text(stringResource(R.string.disk_snap_delete_msg)) },
        confirmButton = { TextButton({ runOp("drop-snapshot", remove); remove = "" }) { Text(stringResource(R.string.action_delete)) } },
        dismissButton = { TextButton({ remove = "" }) { Text(stringResource(R.string.action_cancel)) } }
    )
}

@Composable
internal fun RestoreDialog(close: () -> Unit, restore: (String) -> Unit) {
    val ctx = LocalContext.current
    var path by rememberSaveable { mutableStateOf("") }
    val backups by produceState(emptyList<Pair<String, String>>()) {
        value = withContext(Dispatchers.IO) {
            rootRead("find $alsDir/backups -mindepth 2 -maxdepth 2 -name manifest.json -type f").lines().filter { it.startsWith("/") }.mapNotNull {
                runCatching {
                    val data = JSONObject(rootRead("cat " + quote(it)))
                    val config = data.getJSONObject("config")
                    File(it).parent.orEmpty() to ctx.getString(R.string.restore_media_count, config.getString("name"), data.getJSONArray("media").length())
                }.getOrNull()
            }
        }
    }
    AlertDialog(close, title = { Text(stringResource(R.string.restore_title)) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Caption(stringResource(R.string.restore_hint))
            backups.forEach { (dir, title) -> Line(title, File(dir).name, { path = dir }) }
            ALSTextField(stringResource(R.string.restore_dir_label), path, path = true) { path = it }
        }
    }, confirmButton = { TextButton({ restore(path.trim()) }, enabled = path.startsWith("/")) { Text(stringResource(R.string.restore_btn)) } },
        dismissButton = { TextButton(close) { Text(stringResource(R.string.action_cancel)) } })
}

@Composable
private fun OfflineDisk(path: String, chain: JSONArray) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val fmt = chain.getJSONObject(0).getString("format")
    val actions = remember(fmt, chain.length(), ctx) {
        buildList {
            add(ctx.getString(R.string.offline_op_map) to "map")
            if (fmt in listOf("qcow2", "qcow", "vdi", "vmdk", "vhdx", "qed")) add(ctx.getString(R.string.offline_op_check) to "check")
            if (fmt in listOf("raw", "qcow2", "qcow", "vdi", "vmdk", "vhdx", "qed", "vpc", "parallels")) add(ctx.getString(R.string.offline_op_clone) to "clone")
            add(ctx.getString(R.string.offline_op_flatten) to "flatten")
            add(ctx.getString(R.string.offline_op_grow) to "grow")
            if (chain.length() > 1) add(ctx.getString(R.string.offline_op_branch) to "branch")
        }
    }
    var op by remember(path, actions) { mutableStateOf(actions.first().first) }
    var name by remember(path) { mutableStateOf("") }
    var size by remember { mutableStateOf("") }
    var result by remember(path, op) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val code = actions.firstOrNull { it.first == op }?.second ?: actions.first().second
    val source = if (code == "branch") chain.getJSONObject(1).getString("filename") else path
    val target = "$images/$name." + (if (code == "clone") fmt else "qcow2")
    val copy = code != "map" && code != "check"
    Panel {
        ALSChoiceField(stringResource(R.string.offline_op_label), op, actions.map { it.first }) { op = it }
        if (copy) {
            ALSTextField(stringResource(R.string.offline_new_name), name) { name = it }
            if (code == "grow") ALSTextField(stringResource(R.string.offline_target_mib), size, numeric = true) { size = it }
            Caption("$source → $target")
        }
        TextButton({
            busy = true
            scope.launch {
                result = withContext(Dispatchers.IO) {
                    runCatching {
                        if (copy) {
                            val more = if (code == "grow") arrayOf(Math.multiplyExact(size.toLong(), 1048576L).toString()) else emptyArray()
                            tool("tasks", "submit", "disk", code, source, target, *more)
                            ctx.getString(R.string.offline_task_submitted)
                        } else if (code == "map") {
                            val rows = JSONArray(tool("disk", "map", source)).rows()
                            val dataLabel = ctx.getString(R.string.offline_map_data)
                            val zeroLabel = ctx.getString(R.string.offline_map_zero)
                            ctx.getString(R.string.offline_map_summary, rows.size, bytes(rows.filter { it.optBoolean("data") }.sumOf { it.getLong("length") })) +
                                rows.take(32).joinToString("") { "\n" + bytes(it.getLong("start")) + "  + " + bytes(it.getLong("length")) + " · " + if (it.optBoolean("data")) dataLabel else zeroLabel }
                        } else ctx.getString(R.string.offline_check_ok, JSONObject(tool("disk", "check", source)).optInt("check-errors"))
                    }.getOrElse { it.message.orEmpty() }
                }
                busy = false
            }
        }, enabled = !busy && (!copy || name.isNotBlank() && '/' !in name && '\n' !in name)) {
            Text(stringResource(if (copy) R.string.offline_btn_copy else R.string.offline_btn_analyze))
        }
        if (result.isNotBlank()) SelectionContainer { Caption(result) }
    }
}
